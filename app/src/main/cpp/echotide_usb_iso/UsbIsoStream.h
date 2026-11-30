// 自写的 usbfs 等时输出：不经内核音频栈，直接把 PCM 交给 USB 音频端点的等时 URB 环。
//
// 之所以要有这一层：Java 的 USB 主机 API 只支持批量与中断传输（UsbRequest 的类注释明写
// "bulk and interrupt endpoints"，UsbEndpoint 亦标注等时端点不受支持），而 USB 音频的数据流走的正是
// 等时端点。故数据的最后一公里必须由原生层经 usbfs 提交 URB 完成——本文件即那一层的核心。
#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

/** usbfs 的 URB 结构体由平台头文件给出，此处只前置声明以免把内核头带进所有引用方 */
struct usbdevfs_urb;

class UsbIsoStream {
public:
    /**
     * 建流参数。速度相关量由本层自行求解，不要求调用方了解 USB 速度：
     * 服务间隔频率取自设备 fd 的速度查询与端点的 bInterval，标称每包帧数再由采样率与此频率算出。
     */
    struct Config {
        int fd = -1;
        uint8_t outEndpoint = 0;
        /** 每帧字节数：声道数 × 子槽字节数 */
        int frameBytes = 0;
        /** 单个样本的字节数，会话增益按它认样本边界 */
        int subslotBytes = 0;
        /** 端点声明的每服务间隔最大字节数，决定单包帧数上限 */
        int maxPacketBytes = 0;
        /** 显式反馈端点；0 表示设备为同步或自适应，无需跟随 */
        uint8_t feedbackEndpoint = 0;
        int feedbackMaxPacketBytes = 0;
        int sampleRate = 0;
        /** 端点的 bInterval：高速下服务间隔为 2^(bInterval-1) 个微帧 */
        int interval = 1;
        /** 每个 URB 承载的服务间隔数 */
        int packetsPerUrb = 0;
        /** 在飞 URB 个数的**下限**：本层另按 [inFlightTargetMs] 与真实包率抬高，见 start() */
        int urbCount = 0;
        /** 在飞段的目标时长（毫秒）：调度余量按时间给定，由本层折算成 URB 个数 */
        int inFlightTargetMs = 0;
        /** 环形缓冲容量（字节） */
        int ringBytes = 0;
        /**
         * 建流后先送出的静音帧数。
         *
         * 端点按新的采样率与备用设置重开之后，设备要先稳定自己的时钟与内部缓冲，这段时间里它可能丢掉
         * 头几个包。建流时在飞段本来就排着一整段零（见 start()），本值是在那之上再补一小段：它不是
         * 替代品，而是把「设备重开后偏离期要多久」写成显式的一档，免得那一段余量取决于在飞段折算出来的
         * 时长。静音期间不取环、不计欠载、不计已送出。
         */
        int leadSilenceFrames = 0;
    };

    struct Stats {
        /** 已装入 URB 的帧数：提交即计入 */
        uint64_t framesSent = 0;
        /**
         * 已由主机侧送出的帧数：URB 回收时按各包实际长度累计。
         *
         * 与 framesSent 差着在飞 URB 那一整段（本层按目标时长折算，两种总线速度下都是 64ms）。
         * 播放位置只能取自本值——按提交量报位置会让进度条与曲末判定整体偏前，而设备内部缓冲的那点余量
         * 已小到不必再管。
         */
        uint64_t framesPlayed = 0;
        uint64_t underruns = 0;
        uint64_t transferErrors = 0;
        bool disconnected = false;
    };

    /**
     * 建流并立即开始送出静音。
     *
     * 参数不可用、或一个 URB 都投不进内核（端点不在当前备用设置上、设备已不可用）时返回 nullptr
     * ——后者意味着这条流写不进去，早失败才有补救余地，见 start()。
     */
    static std::unique_ptr<UsbIsoStream> create(const Config& config);

    ~UsbIsoStream();
    UsbIsoStream(const UsbIsoStream&) = delete;
    UsbIsoStream& operator=(const UsbIsoStream&) = delete;

    /**
     * 阻塞写入，供播放线程调用。环形缓冲写满时阻塞，而非丢弃数据——直出链路上丢一帧就是一声爆音。
     *
     * @return 实际接纳的字节数；流已停止或设备已拔出时返回 -1，调用方据此结束本次输出。
     */
    long write(const uint8_t* data, size_t bytes);

    /** 等到已写入的数据全部送出设备；曲末排空用 */
    void drain();

    /**
     * 作废环内尚未送出的数据，并把两个帧计数归零。
     *
     * 换曲与跳转要的是「丢弃待播量」而不是「拆掉这条流」：端点一关一开，设备会重新锁一次时钟并在此
     * 期间失声（见 [setPaused] 的说明），而环内作废不会让端点与备用设置发生任何变化。已进入在飞 URB
     * 的那一段撤不回，仍会送出——它最多是一个在飞段的时长。
     *
     * 调用前应先用 [setSessionVolumeScale] 把增益降到零并等它收敛（[awaitGainSettled]）：环内余量
     * 直接丢掉就是一记硬切，设备停在某个非零电平上，听感是切换时的那一声"啪"。
     */
    void flushRing();

    /**
     * 设会话增益，按 [rampMs] 线性过渡。
     *
     * 增益落在**送出侧**（填包之后、提交之前），而不是调用方的打包阶段：暂停、切歌、重建三条路径要
     * 淡出的都是「设备接下来会听到的那一段」，它的位置只有这一层知道。按时间而非样本数过渡，故与
     * 环形缓冲的存量、在飞段的深浅都无关。
     *
     * @param target 目标增益，0 到 1
     * @param rampMs 过渡时长；0 表示立即生效
     */
    void setSessionVolumeScale(float target, int rampMs);

    /**
     * 阻塞到增益到达目标值，超过 [timeoutMs] 则返回 false。
     *
     * 淡出之后必须等它走完再作废环或停流，否则被丢掉的正是一段还没播到的波形。
     */
    bool awaitGainSettled(int timeoutMs);

    /**
     * 暂停送流：停止从环形缓冲取数据，改用静音填充。
     *
     * 这一段必须由本层做，不能在调用方"不再写入"了事：**环里已写入而尚未送出的数据就是"待播量"**，
     * 媒体3 的待播判据（`AudioSink.hasPendingData`）正据此决定输出是否就绪。平台路径上暂停会让音频轨
     * 停止消费，待播量因此保留；本层若继续把环里的数据投出去，待播量会一路归零，媒体3 据此判输出已空、
     * 把播放状态打回缓冲中并停掉渲染器——表现就是"一暂停就卡住、再播起不来"。
     *
     * 设备侧仍持续收到静音包，故时钟不会被放开，恢复时无需重新锁钟。
     */
    void setPaused(bool paused);

    /** 停止送流；可重复调用 */
    void stop();

    Stats stats() const;

private:
    UsbIsoStream() = default;

    struct Urb;
    struct FeedbackUrb;

    bool start(const Config& config);
    void reapLoop();
    Urb* findSlot(usbdevfs_urb* urb);
    void fillAndSubmit(usbdevfs_urb* urb);
    /** 只提交已填好的槽；失败时按非致命/致命分路，非致命保留待补交 */
    bool submitUrb(Urb* slot);
    /** 回收线程每轮先补交上一次提交失败的槽，不重新从环形缓冲取数据 */
    void retryPendingSlots();
    void submitFeedback();
    uint32_t nextPacketFrames();
    void onFeedback(const uint8_t* data, int length);
    size_t readRing(uint8_t* destination, size_t bytes);
    /** 按会话增益缩放一段已填好的包；回收线程专用，按帧推进过渡 */
    void applySessionGain(uint8_t* data, size_t bytes);
    /**
     * 把读位置推进到 [target]，只增不减。
     *
     * 读位置有两个推进方：回收线程取走数据，播放线程作废环内数据（[flushRing]）。两者并发，且后者的
     * 目标值可能已经越过前者的计算依据——直接 store 会让读位置倒退，环里已消费的数据重新变成可读，
     * 表现为同一段音频被再送一遍（听感上就是倒回一小段）。故一律走比较交换，取较大者。
     */
    void advanceRingRead(size_t target);
    /** 环内当前存量（字节）：写位置与读位置之差，两个位置各自单调，故不必取模 */
    size_t ringUsed() const;
    struct Urb {
        /** usbdevfs_urb 及其尾部柔性数组成员 iso_frame_desc[] 的存放地 */
        std::vector<uint64_t> descriptor;
        /** 数据缓冲：packetsPerUrb × 单包上限（已按 bInterval 折算，见 packetBytesPerPacket_） */
        std::vector<uint8_t> buffer;
        usbdevfs_urb* urb = nullptr;
        /** 是否已被提交给内核：回收线程与停机路径都会读写，故按原子量发布 */
        std::atomic<bool> inFlight{false};
        /** 本批中包含的真实音频字节数：回收时据此计入"已送出"，静音填充的部分不算 */
        size_t realBytes = 0;
        /** 已填好但提交失败，等待回收线程补交；补交不得再取环形缓冲，否则会丢掉已取出的数据 */
        std::atomic<bool> pendingSubmit{false};
        /** 连续非致命提交失败次数：达到上限即按设备不可用终止，避免写侧无限等待 */
        int submitAttempts = 0;
    };

    struct FeedbackUrb {
        std::vector<uint64_t> descriptor;
        std::vector<uint8_t> buffer;
        usbdevfs_urb* urb = nullptr;
        std::atomic<bool> inFlight{false};
    };

    Config config_;
    std::vector<std::unique_ptr<Urb>> urbs_;
    std::unique_ptr<FeedbackUrb> feedback_;
    /**
     * 反馈端点已不可用：不再提交，但**不释放** [feedback_]。
     *
     * 释放会让停机路径手里的指针失效（它可能正拿这个指针去撤 URB），而反馈只是自适应时钟的跟随手段，
     * 缺了它包长退回标称值即可，不值得为它引入一处悬空指针。
     */
    std::atomic<bool> feedbackDisabled_{false};
    /** 本层自己持有的 fd：建流时从调用方给的 fd 复制一份，见 start() */
    int fd_ = -1;
    bool highSpeed_ = false;
    int packetsPerSecond_ = 0;
    /**
     * 单个等时包可承载的最大字节数：端点的 wMaxPacketSize 按 2^(bInterval-1) 个服务间隔折算后的结果。
     *
     * wMaxPacketSize 是"每服务间隔"的上界，而 bInterval 大于 1 时一个包跨多个服务间隔送出，故这个值
     * 才是单包的真实上限——包缓冲按它分配，单包帧数也按它夹。见 start()。
     */
    uint32_t packetBytesPerPacket_ = 0;
    uint32_t maxFramesPerPacket_ = 0;
    /** 实际使用的在飞 URB 个数：由配置下限与目标时长共同求出，见 start() */
    int urbCount_ = 0;
    /** 在飞段的时长（微秒）：主机侧能撑住的时间上限，drain 按它等最后一段送出 */
    int64_t inFlightUs_ = 0;

    /**
     * 建流后尚未送出的前导静音字节数（见 Config::leadSilenceFrames）。
     *
     * 只由回收线程按包扣减，而 [flushRing] 会在播放线程上把环内数据作废——本值不随 flush 重置，
     * 故按原子量发布，避免与 flush 的读取构成数据竞争。
     */
    std::atomic<size_t> leadSilenceBytes_{0};

    // 环形缓冲：**单生产者（播放线程写）单消费者（回收线程取）**，数据面上不设共享锁，靠下面两个原子量
    // 的获取/释放语义同步。这不是风格取舍：回收线程的截止期是一个服务间隔，而播放线程随时可能被外部
    // 应用抢走——若两者共用一把普通互斥锁，播放线程在锁内被抢占时高优先级的回收线程会干等在锁上，
    // 优先级提升（kReapThreadPriority）就完全换不来东西。故回收线程取数据时一次也不进锁。
    std::vector<uint8_t> ring_;
    /** 写位置（单调递增，取模得下标）：只由播放线程推进 */
    std::atomic<size_t> ringWrite_{0};
    /** 读位置（单调递增，取模得下标）：只由回收线程推进 */
    std::atomic<size_t> ringRead_{0};

    /**
     * 会话增益：送出侧的最后一级缩放，用于暂停、切歌、重建两侧的防爆音过渡。
     *
     * 三个量都由播放线程写、回收线程读并推进 [gain_]；偶发交错至多让斜坡错开一个包，
     * 不影响正确性，故不设锁——回收线程的数据面不进锁。
     */
    std::atomic<double> gain_{0.0};
    std::atomic<double> gainTarget_{0.0};
    std::atomic<double> gainStep_{0.0};

    /**
     * 等环空间的等待设施：**只有播放线程会在它上面等**（环满时在此等回收线程腾出空间）。
     *
     * 数据同步不靠它（靠上面两个原子量），故锁只在播放线程上用；回收线程腾出空间后只发一次**无锁**通知，
     * 一次也不进这把锁——偶发漏通知至多让播放线程多等一个超时，而 20ms 的超时本就是既定兜底。
     */
    std::mutex ringWaitMutex_;
    std::condition_variable ringCv_;

    // 分包相位：标称每包帧数是分数（如 44.1kHz 高速下为 5.5125），靠 16.16 相位累积摊到整数包上，
    // 长期平均才等于真实速率；直接取整会让时基偏离并在若干秒后累积成可闻的断续
    uint32_t phase_ = 0;
    std::atomic<uint32_t> nominalQ16_{0};
    std::atomic<uint32_t> feedbackQ16_{0};

    /** 反馈值的格式位移，与内核驱动的自适应口径一致；kUnknownShift 表示尚未定标 */
    static constexpr int kUnknownShift = -100;
    int feedbackShift_ = kUnknownShift;

    std::thread reapThread_;
    std::atomic<bool> running_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> primed_{false};
    std::atomic<bool> disconnected_{false};
    /**
     * 在内核手里的 URB 个数（含反馈端点那个）。
     *
     * 停机路径据此判断"能不能释放这些内存"：内核持有 usbdevfs_urb 结构体与数据缓冲的指针，并在回收时
     * 写回状态与各包实际长度，故**未回收的 URB 一经释放就是 use-after-free**——写回落在已被复用或已归还
     * 的堆内存上，进程可能当场消失且不留任何异常。
     */
    std::atomic<int> inFlightCount_{0};
    /** 停机时未能回收的 URB 数大于零：此时必须放弃释放，见析构 */
    std::atomic<bool> abandoned_{false};
    std::atomic<uint64_t> framesSent_{0};
    std::atomic<uint64_t> framesPlayed_{0};
    std::atomic<uint64_t> underruns_{0};
    std::atomic<uint64_t> transferErrors_{0};
};
