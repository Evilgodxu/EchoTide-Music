// 自写的 usbfs 等时输出：不经内核音频栈，直接把 PCM 交给 USB 音频端点的等时 URB 环。
//
// 之所以要有这一层：Java 的 USB 主机 API 只支持批量与中断传输（UsbRequest 的类注释明写
// "bulk and interrupt endpoints"，UsbEndpoint 亦标注等时端点不受支持），而 USB 音频的数据流走的正是
// 等时端点。故数据的最后一公里必须由原生层经 usbfs 提交 URB 完成——本文件即那一层的核心。
//
// 实现上只用 pthread 与裸内存，不碰 std 容器、std::thread 与异常：本库的每条线程都按音频档运行，
// 而 C++ 异常运行时要带进 libunwind 与 libc++abi 两整套栈展开逻辑（约 22 KB，占最终产物的三成）。
// 这里的失败路径一律返回错误码，线程与互斥量直接对应 pthread 原语。
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <pthread.h>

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
        /** 环形缓冲容量（字节）：写侧一律填满，容量即水位 */
        int ringBytes = 0;
    };

    struct Stats {
        /**
         * 已由主机侧送出的帧数：URB 回收时按各包实际长度累计。
         *
         * 播放位置只能取自本值——按提交量报位置会让进度条与曲末判定整体偏前，而设备内部缓冲的那点余量
         * 已小到不必再管。
         */
        uint64_t framesPlayed = 0;
        uint64_t underruns = 0;
        /** 未被设备如实收走的帧数：短包、零包与整条错误 URB 合计 */
        uint64_t lostFrames = 0;
        uint64_t shortPackets = 0;
        uint64_t zeroPackets = 0;
        uint64_t failedUrbs = 0;
        /** 本条流出现过任何传输丢失；只有新建流才清零 */
        bool transportUnverified = false;
        /** 线上负载审计已通过（真实音频非恒定，已吸收瞬时淡入淡出） */
        bool payloadVerified = false;
        /** 负载审计连续失败时长（毫秒）；0 表示当前通过或尚无判断 */
        uint64_t payloadConstantMs = 0;
    };

    /**
     * 建流并立即开始送出静音。
     *
     * 参数不可用、或一个 URB 都投不进内核（端点不在当前备用设置上、设备已不可用）时返回 nullptr
     * ——后者意味着这条流写不进去，早失败才有补救余地，见 start()。
     */
    static UsbIsoStream* create(const Config& config);

    /** 释放 [create] 交出的句柄；可传 nullptr。句柄用 malloc 分配，故不配对 delete */
    static void destroy(UsbIsoStream* stream);

    UsbIsoStream(const UsbIsoStream&) = delete;
    UsbIsoStream& operator=(const UsbIsoStream&) = delete;

    /**
     * 写入，供播放线程调用。
     *
     * 写不进的部分不丢弃（直出链路上丢一帧就是一声爆音），而是**只等 [waitBudgetMs]** 就交回调用方：
     * media3 的 `AudioSink.handleBuffer` 不得阻塞，平台路径也是按 `WRITE_NON_BLOCKING` 写的。余量由
     * 调用方下一轮再喂，那一轮的间隔本就是渲染器的既有时序。
     *
     * @return 实际接纳的字节数（可能为 0）；流已停止或设备已拔出时返回 -1，调用方据此结束本次输出。
     */
    long write(const uint8_t* data, size_t bytes, int waitBudgetMs);

    /** 等到已写入的数据全部被取进 URB；曲末排空用 */
    void drain();

    /**
     * 作废环内尚未送出的数据，并把两个帧计数归零。
     *
     * 换曲与跳转要的是「丢弃待播量」而不是「拆掉这条流」：端点一关一开，设备会重新锁一次时钟并在此
     * 期间失声（见 [setPaused] 的说明），而环内作废不会让端点与备用设置发生任何变化。已进入在飞 URB
     * 的那一段撤不回，仍会送出——它最多是一个在飞段的时长。
     */
    void flushRing();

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

    /**
     * 淡出并把零电平送到设备上稳定 [silenceMs] 后返回，供停流、退零带宽或改采样率前使用。
     *
     * 仅把淡出尾巴装进 URB 并不等于设备已经播出：在飞 URB 里仍可能排着数十毫秒的满幅 PCM。
     * 须等这些段连同淡出尾巴都回收完，并再送出一段连续全零包，设备的模拟端才真正落在零电平。
     */
    void fadeOutAndSettle(int32_t silenceMs, int32_t timeoutMs);

    Stats stats() const;

private:
    UsbIsoStream();
    ~UsbIsoStream();

    struct Urb;
    struct FeedbackUrb;

    /** 回收线程入口：pthread 只收 void*，转到成员函数 */
    static void* threadEntry(void* self);

    bool start(const Config& config);
    void reapLoop();
    Urb* findSlot(usbdevfs_urb* urb);
    void fillAndSubmit(usbdevfs_urb* urb);
    /** 结算一次数据 URB 的完成结果：传输丢失统计与线上负载审计 */
    void accountCompletion(Urb* slot, usbdevfs_urb* completed);
    /** 检查 PCM 线上负载不是恒定值：解出各帧声道 0 样本，至少出现两个不同值才算真实音频 */
    bool auditPcmPayload(const uint8_t* buffer, size_t bytes) const;
    /** 记录一次负载审计结果；瞬时失败在宽限期内不清除已验证状态 */
    void observePayloadAudit(bool ok, int64_t nowMs);
    /** 只提交已填好的槽；失败时按非致命/致命分路，非致命保留待补交 */
    bool submitUrb(Urb* slot);
    /** 回收线程每轮先补交上一次提交失败的槽，不重新从环形缓冲取数据 */
    void retryPendingSlots();
    void submitFeedback();
    uint32_t nextPacketFrames();
    void onFeedback(const uint8_t* data, int length);
    size_t readRing(uint8_t* destination, size_t bytes);
    /** 暂停前把即将送出的那一段压成斜坡：复制到独立的尾巴缓冲，环被冲刷也不受影响 */
    void beginPauseFade();
    size_t takeFade(uint8_t* destination, size_t bytes);
    /** 恢复后对前若干帧施加淡入 */
    void applyFadeIn(uint8_t* data, size_t bytes);
    void scaleFadeSample(uint8_t* sample, int32_t gainQ15) const;
    int32_t fadeFramesForMs(int ms) const;
    int32_t fadeFrames() const;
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
    /** 释放 URB 与环形缓冲；在飞 URB 仍在内核手里时不得调用，见析构 */
    void freeStorage();

    struct Urb {
        /** usbdevfs_urb 及其尾部柔性数组成员 iso_frame_desc[] 的存放地（整块 calloc 出来） */
        usbdevfs_urb* urb = nullptr;
        /** 数据缓冲：packetsPerUrb × 单包上限（已按 bInterval 折算，见 packetBytesPerPacket_） */
        uint8_t* buffer = nullptr;
        /** 是否已被提交给内核：回收线程与停机路径都会读写，故按原子量发布 */
        std::atomic<bool> inFlight{false};
        /** 本批中包含的真实音频字节数：回收时据此计入"已送出"，静音填充的部分不算 */
        size_t realBytes = 0;
        /** 已填好但提交失败，等待回收线程补交；补交不得再取环形缓冲，否则会丢掉已取出的数据 */
        std::atomic<bool> pendingSubmit{false};
        /** 本批内容是否适合做负载审计：完整真实音频，未处于暂停、淡入淡出或补零状态 */
        bool auditEligible = false;
        /** 连续非致命提交失败次数：达到上限即按设备不可用终止，避免写侧无限等待 */
        int submitAttempts = 0;
    };

    struct FeedbackUrb {
        usbdevfs_urb* urb = nullptr;
        uint8_t* buffer = nullptr;
        int bufferBytes = 0;
    };

    Config config_;
    /** urbCount_ 个槽，容量单独记：建流中途失败时析构要按已构造的数量收尾 */
    Urb* urbs_ = nullptr;
    int urbCapacity_ = 0;
    int urbCount_ = 0;
    FeedbackUrb* feedback_ = nullptr;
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

    /**
     * 写侧停滞判定：读位置上次推进的时刻。
     *
     * 环满不必阻塞等，于是「设备不再消费」这件事只能靠时间判——读位置超过上限没动过，就是设备已不再取数。
     * 读位置只在 [write] 里比对，而计时基准还要被 [setPaused] 重置（暂停期间读位置本就不动，
     * 那段静默不能算作停滞），故它是原子量。
     */
    size_t lastReadSeen_ = 0;
    std::atomic<int64_t> lastProgressMs_{0};
    /**
     * 回收线程最近一轮循环的时刻（单调毫秒）。
     *
     * 读位置停滞有两种来源：设备不再取数，或回收线程自己被系统按进程调度组降级/冻结而没能运行。
     * 写侧在停滞超时后据此区分两者，避免把一条完好的独占流判成设备失联。
     */
    std::atomic<int64_t> lastReapLoopMs_{0};

    // 环形缓冲：**单生产者（播放线程写）单消费者（回收线程取）**，数据面上不设共享锁，靠下面两个原子量
    // 的获取/释放语义同步。这不是风格取舍：回收线程的截止期是一个服务间隔，而播放线程随时可能被外部
    // 应用抢走——若两者共用一把普通互斥锁，播放线程在锁内被抢占时高优先级的回收线程会干等在锁上，
    // 优先级提升（kReapThreadPriority）就完全换不来东西。故回收线程取数据时一次也不进锁。
    uint8_t* ring_ = nullptr;
    size_t ringBytes_ = 0;
    /** 写位置（单调递增，取模得下标）：只由播放线程推进 */
    std::atomic<size_t> ringWrite_{0};
    /** 读位置（单调递增，取模得下标）：只由回收线程推进 */
    std::atomic<size_t> ringRead_{0};

    /**
     * 暂停/恢复用的淡化尾巴：暂停时从环的读位置复制并压坡，回收线程优先于环数据取用。
     * 与环同一套单生产者单消费者约定，交接靠发布计数的获取/释放语义。
     */
    uint8_t* fadeBuffer_ = nullptr;
    size_t fadeBufferBytes_ = 0;
    std::atomic<size_t> fadePublished_{0};
    std::atomic<size_t> fadeConsumed_{0};
    /** 恢复后还要淡入的帧数 */
    std::atomic<int32_t> fadeInRemaining_{0};
    /** 本次淡入的总帧数：新流用长淡入，暂停恢复用短淡入；随暂停态一起发布 */
    int32_t fadeInTotal_ = 0;

    /**
     * 等环空间的等待设施：**只有播放线程会在它上面等**（环满时在此等回收线程腾出空间）。
     *
     * 数据同步不靠它（靠上面两个原子量），故锁只在播放线程上用；回收线程腾出空间后只发一次**无锁**通知，
     * 一次也不进这把锁——偶发漏通知至多让播放线程多等一个超时，而 20ms 的超时本就是既定兜底。
     * 条件量按单调时钟计时：墙钟被拨动不该让等待超时提前或推迟。
     */
    pthread_mutex_t ringWaitMutex_;
    pthread_cond_t ringCv_;

    // 分包相位：标称每包帧数是分数（如 44.1kHz 高速下为 5.5125），靠 16.16 相位累积摊到整数包上，
    // 长期平均才等于真实速率；直接取整会让时基偏离并在若干秒后累积成可闻的断续
    uint32_t phase_ = 0;
    std::atomic<uint32_t> nominalQ16_{0};
    std::atomic<uint32_t> feedbackQ16_{0};

    /** 反馈值的格式位移，与内核驱动的自适应口径一致；kUnknownShift 表示尚未定标 */
    static constexpr int kUnknownShift = -100;
    int feedbackShift_ = kUnknownShift;

    pthread_t reapThread_{};
    bool reapThreadStarted_ = false;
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
    std::atomic<uint64_t> framesPlayed_{0};
    std::atomic<uint64_t> underruns_{0};
    std::atomic<uint64_t> lostFrames_{0};
    std::atomic<uint64_t> shortPackets_{0};
    std::atomic<uint64_t> zeroPackets_{0};
    std::atomic<uint64_t> failedUrbs_{0};
    std::atomic<bool> transportUnverified_{false};
    /** 负载审计状态：回收线程写、统计读取，均按原子量发布 */
    std::atomic<bool> payloadAuditVerified_{false};
    std::atomic<uint64_t> payloadConstantMs_{0};
    /** 连续审计失败的起点（单调毫秒），0 表示未失败；只在回收线程读写 */
    int64_t payloadConstantSinceMs_ = 0;
};
