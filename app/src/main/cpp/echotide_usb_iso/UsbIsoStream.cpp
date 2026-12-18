#include "UsbIsoStream.h"

#include <errno.h>
#include <linux/usb/ch9.h>
#include <linux/usbdevice_fs.h>
#include <pthread.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <new>

namespace {

/** 等时包完成状态：-EXDEV 表示部分包出错，属正常范畴，不当成整条传输失败 */
constexpr int kStatusPartial = -EXDEV;

/**
 * 无完成事件时每次等待的上限（毫秒）。
 *
 * 回收线程不用阻塞式 REAPURB 而自行等待完成事件，就是为了让停机路径有确定的收尾时机：阻塞式调用在
 * "此刻恰好没有在飞的 URB"时会一直等下去，停机就卡在 join 上——表现是整个进程失去响应。
 */
constexpr int kReapWaitMs = 5;

/** 停机后等待在飞 URB 回收的上限：超时即放弃释放其内存（见析构），不再无限等下去 */
constexpr int kDrainTimeoutMs = 200;

/** 暂停/停流前的淡化时长（毫秒） */
constexpr int kPauseFadeMs = 32;

/** 新流起播的淡入时长（毫秒）：覆盖设备重新锁钟与上电稳定的瞬态 */
constexpr int kStreamStartFadeMs = 180;

/** 淡化尾巴的缓冲字节数：48k/24bit 立体声下远超 20ms 所需 */
constexpr int kFadeBufferBytes = 32 * 1024;

/**
 * 环满后判设备是否还在消费的时限（毫秒）。
 *
 * 环满时不再原地等一整秒：写侧只等一小段就把余量交回调用方（media3 的 handleBuffer 不得阻塞）。
 * 于是「设备已不再消费」只能靠时间判据——读位置超过本值没推进过，就如实终止这条流，由上层退回平台
 * 路径。丢一段声音远好过整台设备失去响应。
 */
constexpr int kWriteStallTimeoutMs = 1000;

/**
 * 曲末排空的上限（毫秒）：口径同 [kWriteStallTimeoutMs]。
 *
 * 正常设备上环内 80ms 的存量在百毫秒内即排空，本值留足余量；设备不再消费时宁可丢掉尾巴（最多一段
 * 环内存量），也不把播放线程留在原地。
 */
constexpr int kDataDrainTimeoutMs = 500;

/**
 * 非致命提交失败的重试上限。
 *
 * 提交失败的 URB 不会有完成事件，只靠完成回调补交的路径下这只槽就永远空着；全部槽落进该分支时
 * 环形缓冲会写满、播放线程一直等待。这里保留已填好的数据并补交，连续失败到上限后按设备不可用终止，
 * 让写侧拿到明确失败而不是无限期阻塞。
 */
constexpr int kMaxSubmitRetries = 8;

/**
 * 后台调度复核间隔（毫秒）。
 *
 * 系统在进程状态变化（退到后台、熄屏、回前台）时按进程改写 cpuset，会把整个进程的全部线程一起挪进
 * 新组，建流时那一次单线程提级因此会被覆盖；回收线程必须周期性复核并重新提级，不能只提一次。
 */
constexpr int kSchedulingRecheckMs = 200;

/**
 * 回收线程的调度优先级：音频类的 -19（平台侧等价常量 ANDROID_PRIORITY_URGENT_AUDIO）。
 *
 * 本线程的截止期是**一个服务间隔**（高速下 1ms）：每回收一个 URB 就要立刻补一个上去，否则在飞段一旦
 * 被送空，设备侧收到的就是断续。默认优先级下，别的应用启动时那一波 CPU 抢占就足以让本线程误期，
 * 而它误期的表现恰好绕开所有既有计数——环里有数据，欠载计数不响；URB 正常完成，传输错误计数不响。
 *
 * 提升只治**调度**：本线程在音频数据面上因此不得再获取任何共享锁（见 UsbIsoStream 的环形缓冲字段与
 * readRing）。否则抢占只要落在"播放线程持锁"的那一小段上，本线程就会干等在锁上——那把锁会把优先级
 * 一并吃掉，提升等于没做。
 */
constexpr int kReapThreadPriority = -19;

/** 实时策略下的优先级取值：AOSP 音频线程用的也是 2，低于混音线程（3） */
constexpr int kReapThreadRtPriority = 2;

/** 线程调度策略：SCHED_FIFO，0x00000001（与 AOSP libcutils 的 SetSchedFifo 同源） */
constexpr int kSchedFifo = 0x00000001;

/** 负载审计连续失败多久才撤销已验证结论：吸收淡入淡出与瞬时静音段 */
constexpr int64_t kPayloadAuditGraceMs = 1500;

int64_t NowMs() {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return int64_t(now.tv_sec) * 1000 + int64_t(now.tv_nsec) / 1000000;
}

/** 单调时钟的绝对截止点 [ms] 毫秒之后：条件量的等待一律按它计时，墙钟被拨动也不影响超时 */
timespec MonotonicAt(int ms) {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    ts.tv_sec += ms / 1000;
    ts.tv_nsec += long(ms % 1000) * 1000000L;
    if (ts.tv_nsec >= 1000000000L) {
        ts.tv_sec += 1;
        ts.tv_nsec -= 1000000000L;
    }
    return ts;
}

/**
 * 本线程所在 cpuset 组的组名；读不到返回 false。
 *
 * cpuset 子系统挂在 /dev/cpuset 下（Android 一向如此，版本差别只在是否按 uid 再分层）。低版本每层是
 * 普通目录、接口叫 `tasks`，高版本是符号链接、接口叫 `cgroup.threads`，故两种都试一次。
 */
bool CurrentCpusetGroup(char* group, size_t size) {
    const char* entries[] = {"/dev/cpuset/cgroup.threads", "/dev/cpuset/tasks"};
    char link[256];
    for (const char* entry : entries) {
        ssize_t length = readlink(entry, link, sizeof(link) - 1);
        if (length <= 0) continue;
        link[length] = '\0';
        // 去掉尾部的分隔符，组名才是最后一段目录名
        while (length > 0 && link[length - 1] == '/') link[--length] = '\0';
        const char* name = strrchr(link, '/');
        name = name != nullptr ? name + 1 : link;
        const size_t nameBytes = strlen(name);
        if (nameBytes == 0 || nameBytes >= size) continue;
        memcpy(group, name, nameBytes);
        group[nameBytes] = '\0';
        return true;
    }
    return false;
}

/** 所在组是否为后台组：是则线程被限制在小核与后台配额上。组名读不到时按后台处理，宁肯多试一次提级 */
bool IsBackgroundCpuset() {
    char group[64];
    if (!CurrentCpusetGroup(group, sizeof(group))) return true;
    // Android 的白名单组：前台、可见、顶部应用（厂商常在名字里再带 rt、reserved 之类的后缀）
    return strstr(group, "top-app") == nullptr &&
           strstr(group, "foreground") == nullptr &&
           strstr(group, "visible") == nullptr;
}

/**
 * 把本线程挪到 [group] 组；组不存在或不可写时返回 false。
 *
 * 接口文件随 cgroup 版本而变，口径与平台 task profile 一致：v1 下组是 cpuset 控制器自己的目录，
 * 线程接口为 `tasks`；v2 下 cpuset 是统一层级的一棵子树，线程接口为 `cgroup.threads`。
 * 写的是线程号，故只动本线程，进程其余线程留在原组。
 */
bool MoveSelfToCpuset(const char* group) {
    char path[128];
    const char* threadFiles[] = {"/cgroup.threads", "/tasks"};
    for (const char* name : threadFiles) {
        const int length = snprintf(path, sizeof(path), "/dev/cpuset/%s%s", group, name);
        if (length <= 0 || size_t(length) >= sizeof(path)) continue;
        FILE* file = fopen(path, "we");
        if (file == nullptr) continue;
        const bool written = fprintf(file, "%d", gettid()) > 0;
        if (written && fclose(file) == 0) return true;
        if (!written) fclose(file);
    }
    return false;
}

/**
 * 把送流线程提到音乐播放能拿到的最高档。
 *
 * **只调 nice 不够**：Android 另有一套按进程状态分的调度组，进程被判为后台时（退到后台、熄屏）线程会被
 * 放进后台 cpuset，只在小核上跑并受后台 CPU 配额限制。进了那个组，nice 再负也只在小核队列里排队，
 * 而本线程的截止期是一个服务间隔——错过的服务间隔不补送，听感就是断续。
 *
 * 故三步，逐级退让，任一步被拒都不致命：
 * 1. nice 提到音频档（-19），平台的 uclamp 线程钩子会据 nice 重新判组，常能顺带把线程带出后台组；
 * 2. 复核所在组，若仍在后台组就显式改到 top-app（退一步 foreground）；
 * 3. 最后尝试 SCHED_FIFO：需要调度能力，平台只给音频类应用与进程处于可感知状态时的那类线程，
 *    拿不到就停在 nice 档。
 *
 * 三步对前后台一视同仁，但**不是一次性的**：nice 与实时策略按线程记，会一直保留；cpuset 组却随
 * 进程状态由系统按进程改写，进程退到后台时系统会把全部线程一起挪进后台组，覆盖这里的单线程提级。
 * 故 [reapLoop] 周期复核并重新提级，见 kSchedulingRecheckMs。
 */
void ApplyAudioScheduling() {
    setpriority(PRIO_PROCESS, 0, kReapThreadPriority);
    if (IsBackgroundCpuset()) {
        if (!MoveSelfToCpuset("top-app")) (void) MoveSelfToCpuset("foreground");
    }
    sched_param param{};
    param.sched_priority = kReapThreadRtPriority;
    (void) pthread_setschedparam(pthread_self(), kSchedFifo, &param);
}

uint32_t readU24(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16);
}

uint32_t readU32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

/**
 * 提交失败是否意味着这条流再无可能恢复。
 *
 * 设备已拔出、连接已关闭、接口已归还，这三类都让后续提交必然同样失败——任其反复失败会让环再也腾不出
 * 空间，播放线程随之永久阻塞。其余错误（如瞬时带宽不足）留给下一次机会即可。
 */
bool isFatalSubmitError(int code) {
    return code == ENODEV || code == ESHUTDOWN || code == EBADF || code == ENOENT || code == ENXIO;
}

/** 安置 usbdevfs_urb 及其尾部柔性数组成员：整块按 8 字节对齐、清零 */
usbdevfs_urb* allocUrb(int packetCount) {
    const size_t bytes = sizeof(usbdevfs_urb) + sizeof(usbdevfs_iso_packet_desc) * size_t(packetCount);
    return static_cast<usbdevfs_urb*>(calloc(1, bytes));
}

/** [ms] 毫秒的睡眠，供回收线程在断开后短等一次 */
void SleepMs(int ms) {
    timespec ts{ms / 1000, long(ms % 1000) * 1000000L};
    nanosleep(&ts, nullptr);
}

}  // namespace

UsbIsoStream::UsbIsoStream() {
    pthread_mutex_init(&ringWaitMutex_, nullptr);
    pthread_condattr_t attributes;
    pthread_condattr_init(&attributes);
    // 按单调时钟计时：墙钟被拨动不该让等待提前返回或拖长
    pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
    pthread_cond_init(&ringCv_, &attributes);
    pthread_condattr_destroy(&attributes);
}

UsbIsoStream* UsbIsoStream::create(const Config& config) {
    void* storage = malloc(sizeof(UsbIsoStream));
    if (storage == nullptr) return nullptr;
    UsbIsoStream* stream = new (storage) UsbIsoStream();
    if (!stream->start(config)) {
        destroy(stream);
        return nullptr;
    }
    return stream;
}

void UsbIsoStream::destroy(UsbIsoStream* stream) {
    if (stream == nullptr) return;
    stream->~UsbIsoStream();
    free(stream);
}

UsbIsoStream::~UsbIsoStream() {
    stop();
    // URB 仍在内核手里就一律放弃释放：内核持有 usbdevfs_urb 与数据缓冲的指针，并在回收时把状态与各包
    // 实际长度写回其中，此刻释放用户态内存即 use-after-free（症状是进程无声消失、不留异常）。
    // 停机超时与回收通道已断都由回收线程标记放弃，另有一条它根本没收到的情形——建流中途抛异常时
    // 在飞数已经非零、却没人再回收——故这里按在飞数再兜一次
    if (inFlightCount_.load() > 0) abandoned_ = true;
    // 环不吃内核指针，任何时候都能还；URB 则只在未被放弃时才释放
    if (ring_ != nullptr) {
        free(ring_);
        ring_ = nullptr;
        ringBytes_ = 0;
    }
    if (fadeBuffer_ != nullptr) {
        free(fadeBuffer_);
        fadeBuffer_ = nullptr;
        fadeBufferBytes_ = 0;
    }
    if (!abandoned_.load()) freeStorage();
    // 关闭本层自己复制的那份 fd（见 start）。停机后回收线程已 join，此时不再有 ioctl 在飞
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }
    pthread_cond_destroy(&ringCv_);
    pthread_mutex_destroy(&ringWaitMutex_);
}

void UsbIsoStream::freeStorage() {
    for (int i = 0; i < urbCapacity_; ++i) {
        free(urbs_[i].buffer);
        free(urbs_[i].urb);
        urbs_[i].~Urb();
    }
    free(urbs_);
    urbs_ = nullptr;
    urbCapacity_ = 0;
    if (feedback_ != nullptr) {
        free(feedback_->buffer);
        free(feedback_->urb);
        feedback_->~FeedbackUrb();
        free(feedback_);
        feedback_ = nullptr;
    }
}

bool UsbIsoStream::start(const Config& config) {
    config_ = config;
    // 失败原因不分类上报：调用方只按 nullptr 判失败，把原因细分出来没有消费者
    if (config_.fd < 0 || config_.frameBytes <= 0 || config_.maxPacketBytes <= 0 ||
        config_.sampleRate <= 0 || config_.packetsPerUrb <= 0 || config_.urbCount <= 0 ||
        config_.ringBytes <= 0 || config_.subslotBytes <= 0 || config_.subslotBytes > 4 ||
        config_.frameBytes % config_.subslotBytes != 0) {
        return false;
    }
    // 自己复制一份 fd 而不是直接用它：调用方随时可能因拔插或归还设备而关掉连接，而内核会把那个编号
    // 立刻回收给别的打开操作——继续用原编号发 ioctl 就打到别人的文件上去了。复制后本层的生命周期
    // 与调用方解耦：即便连接已关，本层收到的也只是设备已不可用，而不会误伤无关的文件
    fd_ = ::dup(config_.fd);
    if (fd_ < 0) return false;

    // 服务间隔频率取决于 USB 速度：高速为 8000 个微帧/秒，其余为 1000 个帧/秒。
    // 速度取自平台自身的查询口（libusb 也是这么得到的），拿不到时按最大包长反推：
    // 全速等时端点的单包上限为 1023 字节，超过它只可能是更快的总线
    const int speed = ioctl(fd_, USBDEVFS_GET_SPEED);
    if (speed >= 0) {
        highSpeed_ = speed >= USB_SPEED_HIGH;
    } else {
        highSpeed_ = config_.maxPacketBytes > 1023;
    }
    // bInterval 大于 1 表示每 2^(n-1) 个服务间隔才发一包，包随之变大；封顶到 8 个间隔
    const int shift = std::min(std::clamp(config_.interval, 1, 16) - 1, 3);
    packetsPerSecond_ = (highSpeed_ ? 8000 : 1000) >> shift;

    // wMaxPacketSize 是**每服务间隔**的上界，而一个包跨 2^shift 个服务间隔送出，故单包可承载的字节数是
    // 它的 2^shift 倍。不乘这个倍数会把包长错误地夹到 1/2^shift：轻则每包少送帧、环一路积压并让设备持续
    // 欠载（听感是连续断续），重则标称包长直接超过上限、start() 判整条流建不起来（表现为这台设备"独占
    // 一开就没声、退回平台"）。包缓冲按本值分配，否则夹后的包长会写出分配范围之外
    packetBytesPerPacket_ = uint32_t(config_.maxPacketBytes) << shift;
    maxFramesPerPacket_ = packetBytesPerPacket_ / uint32_t(config_.frameBytes);
    if (maxFramesPerPacket_ == 0) return false;
    const uint32_t nominalFrames = uint32_t(config_.sampleRate) / uint32_t(packetsPerSecond_);
    if (nominalFrames == 0 || nominalFrames > maxFramesPerPacket_) return false;
    // 标称每包帧数是分数，用 16.16 定点保存，由相位累积摊到整数包上
    nominalQ16_.store(uint32_t((uint64_t(config_.sampleRate) << 16) / uint64_t(packetsPerSecond_)));

    // 在飞 URB 数按**时长**求出，而不是按固定个数：余量只有落在时间上才有意义。每个 URB 的时长是
    // packetsPerUrb 个服务间隔——高速下 8 包仅 1ms，配置的 8 个 URB 合起来才 8ms，一次外部应用抢 CPU
    // 就足以把整段在飞耗光；全速下一个 URB 本就长达 8 个服务间隔，既有配置已经够用，不跟着目标再翻倍。
    // 停机排空按本值等待，故它是唯一的在飞口径
    const int usPerUrb = std::max(1, config_.packetsPerUrb * 1000000 / packetsPerSecond_);
    const int targetUrbs = (config_.inFlightTargetMs * 1000 + usPerUrb - 1) / usPerUrb;
    urbCount_ = std::max(config_.urbCount, targetUrbs);

    ringBytes_ = size_t(config_.ringBytes);
    ring_ = static_cast<uint8_t*>(calloc(ringBytes_, 1));
    if (ring_ == nullptr) return false;
    fadeBufferBytes_ = size_t(kFadeBufferBytes);
    fadeBuffer_ = static_cast<uint8_t*>(calloc(fadeBufferBytes_, 1));
    if (fadeBuffer_ == nullptr) return false;
    fadePublished_.store(0);
    fadeConsumed_.store(0);
    // 新建的流从静音起：头几帧淡入，别让设备在任意幅度上突然起振
    const int32_t startFade = fadeFramesForMs(kStreamStartFadeMs);
    fadeInTotal_ = startFade;
    fadeInRemaining_.store(startFade, std::memory_order_release);
    ringWrite_.store(0);
    ringRead_.store(0);
    lastReadSeen_ = 0;
    lastProgressMs_ = NowMs();
    // 环长由调用方按延迟预算给定，且不得短于整段在飞——环比它短时播放线程写不进、回收线程也腾不出，
    // 表现为周期性停顿，该下限由 UsbIsoOutput 在调用前保证

    urbs_ = static_cast<Urb*>(calloc(size_t(urbCount_), sizeof(Urb)));
    if (urbs_ == nullptr) return false;
    for (int i = 0; i < urbCount_; ++i) {
        // 槽里有原子量，不能用 calloc 的零字节当构造；数量按已构造的记，失败时析构才收得干净
        new (urbs_ + i) Urb();
        urbCapacity_ = i + 1;
        urbs_[i].urb = allocUrb(config_.packetsPerUrb);
        urbs_[i].buffer = static_cast<uint8_t*>(
                calloc(size_t(config_.packetsPerUrb) * size_t(packetBytesPerPacket_), 1));
        if (urbs_[i].urb == nullptr || urbs_[i].buffer == nullptr) return false;
    }
    if (config_.feedbackEndpoint != 0) {
        feedback_ = static_cast<FeedbackUrb*>(calloc(1, sizeof(FeedbackUrb)));
        if (feedback_ == nullptr) return false;
        new (feedback_) FeedbackUrb();
        const int packetBytes =
            config_.feedbackMaxPacketBytes > 0 ? config_.feedbackMaxPacketBytes : (highSpeed_ ? 4 : 3);
        feedback_->urb = allocUrb(1);
        feedback_->bufferBytes = packetBytes;
        feedback_->buffer = static_cast<uint8_t*>(calloc(size_t(packetBytes), 1));
        if (feedback_->urb == nullptr || feedback_->buffer == nullptr) return false;
    }

    running_ = true;
    // 先把所有 URB 投出去再起回收线程：投递与回收分处两线程，回收线程阻塞等待完成事件
    for (int i = 0; i < urbCount_; ++i) fillAndSubmit(urbs_[i].urb);
    // 一个 URB 都没进内核：端点不在当前备用设置上（被另一方复位过），或设备已不可用。此时若照常交出
    // 句柄，写侧要等到第一次 write 才失败，而它拿到的只是"这条流写不进去"——分不清是设备没了还是
    // 备用设置没了，也就无从补救。故如实判建流失败，由调用方重设备用设置后再建一次
    if (inFlightCount_.load() == 0) {
        return false;
    }
    if (feedback_ != nullptr) submitFeedback();
    if (pthread_create(&reapThread_, nullptr, &UsbIsoStream::threadEntry, this) != 0) {
        // 线程起不来就没有回收方：在飞的那些只能交给内核在关闭 fd 时撤掉，析构据此放弃释放
        return false;
    }
    reapThreadStarted_ = true;
    return true;
}

void* UsbIsoStream::threadEntry(void* self) {
    static_cast<UsbIsoStream*>(self)->reapLoop();
    return nullptr;
}

long UsbIsoStream::write(const uint8_t* data, size_t bytes, int waitBudgetMs) {
    size_t written = 0;
    const int64_t deadline = NowMs() + int64_t(waitBudgetMs > 0 ? waitBudgetMs : 0);
    while (written < bytes) {
        if (!running_.load() || disconnected_.load()) {
            return written > 0 ? long(written) : -1;
        }
        // 写位置只由本线程推进，故直接读-改-写即可，不必用比较交换。可写量即环内空余：
        // 环按 500ms 建满，容量本身就是水位，写侧只填到满为止
        const size_t write = ringWrite_.load(std::memory_order_relaxed);
        const size_t read = ringRead_.load(std::memory_order_acquire);
        const size_t resident = write > read ? write - read : 0;
        const size_t free = resident < ringBytes_ ? ringBytes_ - resident : 0;
        if (free == 0) {
            // 读位置推进即说明设备仍在取数，停滞计时从这一刻重新起算
            const int64_t now = NowMs();
            if (read != lastReadSeen_) {
                lastReadSeen_ = read;
                lastProgressMs_.store(now, std::memory_order_relaxed);
            }
            // 暂停期间环只进不出，读位置本就不会动：这段静默不是停滞，判在它前面会让暂停超过一秒就
            // 被当成设备失联，恢复播放时第一笔写入拿到 -1，上层随即退回平台路径（表现是"一暂停就掉独占"）。
            // 暂停与恢复都会重置计时基准，见 setPaused
            if (paused_.load()) break;
            if (now - lastProgressMs_.load(std::memory_order_relaxed) >= kWriteStallTimeoutMs) {
                // 读位置不动不一定是设备不再消费：进程被系统降级或冻结时回收线程同样停摆，这段停滞只是
                // 没人取环。当成设备失联会拆掉一条完好的独占流（上层记设备异常并退回平台）。回收线程自己
                // 也超过同一时限没跑过，就顺延计时基准，等调度恢复后再看读位置是否推进
                if (now - lastReapLoopMs_.load(std::memory_order_relaxed) >= kWriteStallTimeoutMs) {
                    lastProgressMs_.store(now, std::memory_order_relaxed);
                } else {
                    // 设备不再消费：如实终止这条流，让写侧拿到失败并退回平台路径，播放线程不陪葬
                    disconnected_ = true;
                    running_ = false;
                    pthread_cond_broadcast(&ringCv_);
                    return written > 0 ? long(written) : -1;
                }
            }
            // 预算内等到空间就继续写；到点交回余量，调用方下一轮再喂（见 kWriteStallTimeoutMs）
            if (now >= deadline) break;
            // 等回收线程腾出空间。等待设施只有本线程会用（回收线程取数据时并不进锁），故不存在
            // "高位线程卡在低位线程持锁的临界区里"那种倒挂。腾出空间的一方都会发通知，见
            // readRing / flushRing / setPaused
            timespec until = MonotonicAt(2);
            pthread_mutex_lock(&ringWaitMutex_);
            pthread_cond_timedwait(&ringCv_, &ringWaitMutex_, &until);
            pthread_mutex_unlock(&ringWaitMutex_);
            continue;
        }
        const size_t head = write % ringBytes_;
        // 整帧才能进环：半帧进了环，回收线程按包长取数就会错位
        const size_t frameBytes = size_t(config_.frameBytes);
        const size_t chunk = std::min(free, bytes - written) / frameBytes * frameBytes;
        if (chunk == 0) break;
        const size_t first = std::min(chunk, ringBytes_ - head);
        memcpy(ring_ + head, data + written, first);
        if (chunk > first) memcpy(ring_, data + written + first, chunk - first);
        // 释放语义：先把数据写完再发布写位置，回收线程据写位置取数据时才看得到这一段
        ringWrite_.store(write + chunk, std::memory_order_release);
        written += chunk;
        lastProgressMs_ = NowMs();
        // 一有真实音频即退出「未起播」态：起播前的空环不算欠载，否则每首开头都会记一次假欠载
        primed_ = true;
    }
    return long(written);
}

void UsbIsoStream::drain() {
    // 环空即已写入的数据全部装进了 URB。存量归零由回收线程推进读位置达成，故等它的通知；
    // 但上限必须有：设备不再消费时，无限等下去就是拿整条播放线程换最后那几十毫秒的尾巴。
    // 在飞的那一段已由内核按服务间隔送出，不必在本层再等一遍（停机走 stop 的 join 即可）
    const int64_t deadline = NowMs() + kDataDrainTimeoutMs;
    while (ringUsed() > 0 && running_.load() && !disconnected_.load()) {
        if (NowMs() >= deadline) break;
        timespec until = MonotonicAt(10);
        pthread_mutex_lock(&ringWaitMutex_);
        pthread_cond_timedwait(&ringCv_, &ringWaitMutex_, &until);
        pthread_mutex_unlock(&ringWaitMutex_);
    }
}

void UsbIsoStream::flushRing() {
    // 读位置追平写位置：环内存量作废，播放线程的可用空间随之回到整条环。在飞 URB 里的那一段不在环上，
    // 无法撤回，仍会送出——这是一个在飞段的时长，本层没有更强的手段（等时 URB 一旦进了内核就由内核
    // 按服务间隔逐个送出）
    advanceRingRead(ringWrite_.load(std::memory_order_acquire));
    // 送出帧计数跟着归零：调用方的记账同一步归零，两边基准必须一致，否则"待播量 = 已写出 − 已送出"会
    // 长期为负，媒体3 据此判输出已空
    framesPlayed_.store(0);
    // 新的一段声音尚未写入：起播前的空环不该记成欠载
    primed_ = false;
    pthread_cond_broadcast(&ringCv_);
}

/**
 * 恢复送流，并唤醒正在等环空间的播放线程。
 *
 * 唤醒必须在这里做，不能只靠回收线程的漏通知兜底。播放线程等环的写法是「先看有没有空间，
 * 没空间再等一次通知」；环满时它等的是「回收线程腾出空间」，而**暂停期间环只进不出，永远腾不出来**。
 * 旧实现在这种情况下只置一遍 paused_ 就交回，下一轮起播把暂停解除时又不通知任何人，播放线程只能
 * 熬满 20ms 的重查超时——而且一旦这 20ms 恰好错开，它还看不到已经腾出的空间，一直熬到写满 1 秒被
 * 判成设备不再消费、整条流按断开终止，退回平台路径。
 *
 * 真正卡住的不只暂停恢复这一处：跳转（flushRing）、切歌、解除暂停都会让环瞬间腾出空间，而它们与
 * 等环的不是同一条线程。故任何腾出空间的一方都要负责唤醒。
 */
void UsbIsoStream::setPaused(bool paused) {
    const bool wasPaused = paused_.load();
    if (paused == wasPaused) return;
    if (paused) {
        // 暂停前把即将送出的那一段压成斜坡：直接切静音就是那一声异响的来源
        beginPauseFade();
    } else {
        // 恢复后前若干帧淡入，接上被斜坡打断的波形
        fadeInTotal_ = fadeFrames();
        fadeInRemaining_.store(fadeInTotal_, std::memory_order_release);
    }
    const bool resumed = !paused && wasPaused;
    paused_.store(paused);
    // 暂停期间读位置不动是既定行为（[fillAndSubmit] 不取环），停滞计时不能把它累计进去：
    // 否则暂停一秒以上，恢复后的第一笔写入就会把设备判成失联。两个方向都重置基准，见 write
    lastProgressMs_.store(NowMs(), std::memory_order_relaxed);
    if (resumed) pthread_cond_broadcast(&ringCv_);
}

void UsbIsoStream::fadeOutAndSettle(int32_t silenceMs, int32_t timeoutMs) {
    if (!running_.load()) return;
    const int64_t deadline = NowMs() + int64_t(std::max(1, timeoutMs));
    // 进入暂停态：先把环头一段复制成斜坡尾巴，后续包在淡出段送完后全部补零
    if (!paused_.load()) setPaused(true);
    // 斜坡只覆盖最先要送出的短段，环内剩余旧数据不再播出，设备随后收到的是连续零电平
    flushRing();
    // 等淡出尾巴全部装进 URB；此后在它前面只剩最多一段在飞 URB 的满幅音频
    while (running_.load() && NowMs() < deadline) {
        if (fadeConsumed_.load(std::memory_order_acquire) >=
            fadePublished_.load(std::memory_order_acquire)) {
            break;
        }
        usleep(1000);
    }
    // 等这段在飞音频与淡出尾巴依次播完，再让连续零电平在设备上保持 silenceMs。
    // 只等淡出装进 URB 就切钟，URB 里排着的旧音频仍会以满幅撞上时钟切换，正是那声"啵"
    const int64_t tailMs = int64_t(std::max(0, config_.inFlightTargetMs)) +
        kPauseFadeMs + int64_t(std::max(0, silenceMs)) + 12;
    const int64_t quietUntil = std::min(deadline, NowMs() + tailMs);
    while (running_.load() && NowMs() < quietUntil) usleep(1000);
}

void UsbIsoStream::stop() {
    // 只落 running_，不撤在飞的 URB：撤（DISCARDURB）是让主机控制器当场掐掉一个等时传输，
    // 设备那边看到的是时间轴上的一个缺口，听感正是换档时那一声"咔哒"。回收线程在 running_ 为假后
    // 只回收不补交，在飞的那一批会按正常节奏送完、正常回收，等时时间轴因此是收干净的
    running_ = false;
    // join 返回即保证在飞 URB 已全部回收（或已标记放弃）。析构路径与关闭 fd 都以此为前提：
    // 内核持有未回收 URB 的指针，早一刻释放就是 use-after-free
    if (reapThreadStarted_) {
        pthread_join(reapThread_, nullptr);
        reapThreadStarted_ = false;
    }
    // 回收线程已 join，此刻环上没有并发读写者，直接归零
    ringWrite_.store(0);
    ringRead_.store(0);
    pthread_cond_broadcast(&ringCv_);
}

UsbIsoStream::Stats UsbIsoStream::stats() const {
    Stats result;
    result.framesPlayed = framesPlayed_.load();
    result.underruns = underruns_.load();
    result.lostFrames = lostFrames_.load(std::memory_order_relaxed);
    result.shortPackets = shortPackets_.load(std::memory_order_relaxed);
    result.zeroPackets = zeroPackets_.load(std::memory_order_relaxed);
    result.failedUrbs = failedUrbs_.load(std::memory_order_relaxed);
    result.transportUnverified = transportUnverified_.load(std::memory_order_acquire);
    result.payloadVerified = payloadAuditVerified_.load(std::memory_order_acquire);
    result.payloadConstantMs = payloadConstantMs_.load(std::memory_order_relaxed);
    return result;
}

void UsbIsoStream::reapLoop() {
    // 本线程按音频档运行（见 ApplyAudioScheduling）：提交与回收都在这条线上，误期即断流。
    // 被拒不是致命错误——照常送流，只是回到了默认档位下更脆弱的状态
    ApplyAudioScheduling();
    int64_t drainDeadline = 0;
    int64_t nextSchedulingCheckMs = NowMs() + kSchedulingRecheckMs;
    lastReapLoopMs_.store(NowMs(), std::memory_order_relaxed);
    while (true) {
        const int64_t loopNowMs = NowMs();
        lastReapLoopMs_.store(loopNowMs, std::memory_order_relaxed);
        // 进程退到后台时系统按进程改写 cpuset，会覆盖建流时的线程级提级；复核到被降组就重新提级，
        // 否则后台配额下错过服务间隔，听感是静音/断续
        if (loopNowMs >= nextSchedulingCheckMs) {
            if (IsBackgroundCpuset()) ApplyAudioScheduling();
            nextSchedulingCheckMs = loopNowMs + kSchedulingRecheckMs;
        }
        const bool running = running_.load();
        const int pending = inFlightCount_.load();
        if (!running) {
            // 停机后只回收、不再投递：在飞的那些必须全部收回来，否则析构路径就不敢释放它们的内存
            if (pending == 0) break;
            if (drainDeadline == 0) {
                drainDeadline = NowMs() + kDrainTimeoutMs;
            } else if (NowMs() > drainDeadline) {
                abandoned_ = true;
                break;
            }
        }

        // 先补交上一轮非致命提交失败的槽：它们没有完成事件，不在这里补就永远不会回到内核手里
        retryPendingSlots();

        usbdevfs_urb* completed = nullptr;
        // 非阻塞回收 + 等完成事件：usbfs 在有待回收 URB 时置 POLLOUT，故这是"等"而非"轮询"。
        // 不用阻塞式 REAPURB 的原因在停机：那时若恰好没有在飞 URB（提交全部失败等情形），
        // 阻塞式调用会一直等下去，停机就卡在 join 上
        if (ioctl(fd_, USBDEVFS_REAPURBNDELAY, &completed) < 0) {
            const int code = errno;
            if (code == EINTR) continue;
            if (code == EAGAIN || code == EWOULDBLOCK) {
                if (!running_.load() && inFlightCount_.load() == 0) break;
                pollfd waiting{fd_, POLLOUT, 0};
                const int ready = poll(&waiting, 1, kReapWaitMs);
                // 设备断开时 poll 立刻以 POLLHUP 返回而不置 POLLOUT，此时短等一次再试，
                // 免得在"再也等不到完成事件"的状态下空转
                if (ready > 0 && (waiting.revents & (POLLHUP | POLLERR)) != 0 &&
                    (waiting.revents & POLLOUT) == 0) {
                    SleepMs(1);
                }
                continue;
            }
            // 回收通道已断（设备消失或连接关闭）：此后任何 URB 都收不回来，故记下放弃
            disconnected_ = true;
            running_ = false;
            if (inFlightCount_.load() > 0) abandoned_ = true;
            break;
        }
        if (completed == nullptr) continue;

        if (feedback_ != nullptr && completed == feedback_->urb) {
            inFlightCount_.fetch_sub(1);
            const int received = completed->iso_frame_desc[0].actual_length != 0
                                     ? int(completed->iso_frame_desc[0].actual_length)
                                     : int(completed->actual_length);
            if (completed->status == 0 && received > 0) {
                onFeedback(feedback_->buffer, received);
            }
            if (running_.load()) submitFeedback();
            continue;
        }

        Urb* slot = findSlot(completed);
        // 不属于本层的 URB：不该出现，忽略以免误减在飞数
        if (slot == nullptr) continue;
        slot->inFlight = false;
        inFlightCount_.fetch_sub(1);

        // 先结算这一批的传输丢失与负载审计，再决定是否继续投递或停机
        accountCompletion(slot, completed);

        if (completed->status != 0 && completed->status != kStatusPartial) {
            if (completed->status == -ENODEV || completed->status == -ESHUTDOWN) {
                // 设备已不可用：不再投递，但**继续回收**——剩下的那些仍在内核手里，
                // 此刻退出会让它们永远收不回来，析构路径就只能放弃释放
                disconnected_ = true;
                running_ = false;
                continue;
            }
        }
        // 回收即表示这一批已由主机侧送出，按各包实际长度累计供播放位置取用。撤下的 URB 以错误完成，
        // 其 actual_length 不反映真实送出量，故只在成功与部分成功时计入
        if (completed->status == 0 || completed->status == kStatusPartial) {
            uint64_t played = 0;
            const unsigned packets = completed->number_of_packets;
            for (unsigned i = 0; i < packets; ++i) {
                played += completed->iso_frame_desc[i].actual_length;
            }
            // 只计入真实音频：环空时补出的静音不是"已播出的内容"，把它一并计入会让播放位置越过已写出的
            // 量，媒体3 据此判输出已空并把播放状态打回缓冲中
            const uint64_t actualFrames = played / size_t(config_.frameBytes);
            framesPlayed_ += std::min<uint64_t>(slot->realBytes / size_t(config_.frameBytes), actualFrames);
        }
        if (running_.load()) fillAndSubmit(completed);
    }
    // 收尾：仍有在飞即意味着它们的内存不能释放，供析构路径判断
    if (inFlightCount_.load() > 0) abandoned_ = true;
}

void UsbIsoStream::accountCompletion(Urb* slot, usbdevfs_urb* completed) {
    if (slot == nullptr || completed == nullptr) return;
    const size_t frameBytes = size_t(config_.frameBytes);
    if (frameBytes == 0) return;

    const unsigned packets = completed->number_of_packets;
    uint64_t lostFrames = 0;
    uint64_t shortPackets = 0;
    uint64_t zeroPackets = 0;
    uint64_t failedUrbs = 0;
    size_t requestedTotal = 0;
    bool lossy = false;

    const bool urbOk = completed->status == 0 || completed->status == kStatusPartial;
    if (!urbOk) {
        // 整条 URB 未正常完成：这一批已提交的音频全部没有送达
        ++failedUrbs;
        lossy = true;
        for (unsigned i = 0; i < packets; ++i) {
            const unsigned requested = completed->iso_frame_desc[i].length;
            requestedTotal += requested;
            lostFrames += requested / frameBytes;
        }
    } else {
        for (unsigned i = 0; i < packets; ++i) {
            const unsigned requested = completed->iso_frame_desc[i].length;
            const unsigned actual = completed->iso_frame_desc[i].actual_length;
            const int status = completed->iso_frame_desc[i].status;
            requestedTotal += requested;
            if (requested == 0) continue;
            if (status == 0 && actual >= requested) continue;
            lossy = true;
            if (actual == 0) {
                ++zeroPackets;
            } else if (actual < requested) {
                ++shortPackets;
            }
            const unsigned credited = std::min(actual, requested);
            const unsigned missing = status != 0 && credited >= requested ? requested : requested - credited;
            lostFrames += missing / frameBytes;
        }
    }

    if (lossy) {
        transportUnverified_.store(true, std::memory_order_release);
        if (lostFrames != 0) lostFrames_.fetch_add(lostFrames, std::memory_order_relaxed);
        if (shortPackets != 0) shortPackets_.fetch_add(shortPackets, std::memory_order_relaxed);
        if (zeroPackets != 0) zeroPackets_.fetch_add(zeroPackets, std::memory_order_relaxed);
        if (failedUrbs != 0) failedUrbs_.fetch_add(failedUrbs, std::memory_order_relaxed);
    }

    // 负载审计仅看完整、真实、未淡化的成功批次；暂停与静音不动已验证状态
    if (slot->auditEligible && completed->status == 0 && !lossy && requestedTotal > 0) {
        observePayloadAudit(auditPcmPayload(slot->buffer, requestedTotal), NowMs());
    }
}

bool UsbIsoStream::auditPcmPayload(const uint8_t* buffer, size_t bytes) const {
    const size_t subslot = size_t(config_.subslotBytes);
    const size_t frameBytes = size_t(config_.frameBytes);
    if (buffer == nullptr || subslot == 0 || frameBytes < subslot) return false;
    const size_t frames = bytes / frameBytes;
    if (frames < 2) return false;
    const size_t channels = std::max<size_t>(1, frameBytes / subslot);
    const size_t limit = std::min<size_t>(frames, 1024);
    bool seen = false;
    uint32_t first = 0;
    for (size_t i = 0; i < limit; ++i) {
        for (size_t ch = 0; ch < channels; ++ch) {
            const uint8_t* sample = buffer + i * frameBytes + ch * subslot;
            uint32_t value = 0;
            for (size_t b = 0; b < subslot; ++b) {
                value |= uint32_t(sample[b]) << (8 * b);
            }
            if (!seen) {
                first = value;
                seen = true;
            } else if (value != first) {
                return true;
            }
        }
    }
    return false;
}

void UsbIsoStream::observePayloadAudit(bool ok, int64_t nowMs) {
    if (ok) {
        payloadConstantSinceMs_ = 0;
        payloadConstantMs_.store(0, std::memory_order_relaxed);
        payloadAuditVerified_.store(true, std::memory_order_release);
        return;
    }
    if (payloadConstantSinceMs_ == 0) payloadConstantSinceMs_ = nowMs;
    const int64_t constantMs = std::max<int64_t>(0, nowMs - payloadConstantSinceMs_);
    payloadConstantMs_.store(uint64_t(constantMs), std::memory_order_relaxed);
    if (payloadAuditVerified_.load(std::memory_order_relaxed) && constantMs >= kPayloadAuditGraceMs) {
        payloadAuditVerified_.store(false, std::memory_order_release);
    }
}

UsbIsoStream::Urb* UsbIsoStream::findSlot(usbdevfs_urb* urb) {
    // 回收返回的就是提交时那个指针
    for (int i = 0; i < urbCount_; ++i) {
        if (urbs_[i].urb == urb) return urbs_ + i;
    }
    return nullptr;
}

void UsbIsoStream::fillAndSubmit(usbdevfs_urb* urb) {
    Urb* slot = findSlot(urb);
    if (slot == nullptr) return;
    // 停机后不再投递：在飞的那些要全部收回来，此时再投出新的就永远收不回来了
    if (!running_.load()) return;

    const bool paused = paused_.load();
    // 暂停期间不从环里取数据：环里攒着的正是"已写出而未播出"的部分，取走它等于把待播量抹平。
    // 例外是暂停淡出的尾巴：它已经复制出来，必须照常送完，设备才是在零电平上停下的
    const bool fadePending = fadeConsumed_.load(std::memory_order_acquire) <
            fadePublished_.load(std::memory_order_acquire);
    const int32_t fadeInBefore = fadeInRemaining_.load(std::memory_order_acquire);
    const bool consuming = !paused || fadePending;
    uint8_t* buffer = slot->buffer;
    size_t offset = 0;
    size_t realBytes = 0;
    bool famished = false;
    bool allPacketsFull = true;
    for (int i = 0; i < config_.packetsPerUrb; ++i) {
        const size_t want = size_t(nextPacketFrames()) * size_t(config_.frameBytes);
        size_t got = 0;
        if (consuming) {
            got = takeFade(buffer + offset, want);
            if (got < want && !paused) {
                // 取数据不进锁——数据面靠原子位置的获取/释放语义同步，见 readRing 与头文件的字段说明
                const size_t fromRing = readRing(buffer + offset + got, want - got);
                if (fromRing > 0) applyFadeIn(buffer + offset + got, fromRing);
                got += fromRing;
            }
        }
        if (got < want) {
            // 补零而非缩短包长：等时端点上短包会让设备的时间轴出现缺口并产生可闻的断续
            std::fill(buffer + offset + got, buffer + offset + want, uint8_t(0));
            allPacketsFull = false;
            // 暂停不是欠载：此刻本来就不该有数据送出
            if (!paused && primed_.load()) famished = true;
        }
        realBytes += got;
        urb->iso_frame_desc[i].length = static_cast<unsigned int>(want);
        urb->iso_frame_desc[i].actual_length = 0;
        urb->iso_frame_desc[i].status = 0;
        offset += want;
    }
    // 按批记一次：一个 URB 里连续几包补零是同一次断粮，逐包计数会让监听方读到放大的次数
    if (famished) ++underruns_;
    slot->realBytes = realBytes;
    // 只有完整真实、未经暂停或淡入淡出改写的音频批才参加负载审计；
    // 静音与补零是预期内容，不能拿它们判死链路
    slot->auditEligible = !paused && !famished && !fadePending && fadeInBefore == 0 &&
            allPacketsFull && realBytes > 0;

    urb->type = USBDEVFS_URB_TYPE_ISO;
    urb->endpoint = config_.outEndpoint;
    urb->status = 0;
    // ISO_ASAP：不指定起始帧，由内核在下一个可用服务间隔送出，避免自算帧号带来的相位偏差
    urb->flags = USBDEVFS_URB_ISO_ASAP;
    urb->buffer = buffer;
    urb->buffer_length = static_cast<int>(offset);
    urb->actual_length = 0;
    urb->start_frame = 0;
    urb->number_of_packets = config_.packetsPerUrb;
    urb->error_count = 0;
    urb->signr = 0;
    urb->usercontext = nullptr;

    submitUrb(slot);
}

bool UsbIsoStream::submitUrb(Urb* slot) {
    if (ioctl(fd_, USBDEVFS_SUBMITURB, slot->urb) < 0) {
        const int code = errno;
        slot->inFlight = false;
        // 提交失败若是设备已不在或接口已被归还，则这条流再无可能恢复：不判定终止的话环再也腾不出空间，
        // 播放线程会一直等在那里——表现为整曲卡死而不是安静地失败
        if (isFatalSubmitError(code)) {
            disconnected_ = true;
            running_ = false;
            // 反向的一次唤醒：本线程是回收线程，而等在环上的是播放线程。终止后写不进去，等下去没有意义
            pthread_cond_broadcast(&ringCv_);
            return false;
        }
        // 非致命失败没有完成事件可等，留下的空槽只能靠这里补交；连续失败到上限按不可用终止
        slot->submitAttempts++;
        if (slot->submitAttempts >= kMaxSubmitRetries) {
            disconnected_ = true;
            running_ = false;
            pthread_cond_broadcast(&ringCv_);
            return false;
        }
        slot->pendingSubmit = true;
        return false;
    }
    slot->pendingSubmit = false;
    slot->submitAttempts = 0;
    slot->inFlight = true;
    inFlightCount_.fetch_add(1);
    return true;
}

void UsbIsoStream::retryPendingSlots() {
    if (!running_.load()) return;
    for (int i = 0; i < urbCount_; ++i) {
        Urb* slot = urbs_ + i;
        if (!slot->pendingSubmit.load()) continue;
        if (slot->inFlight.load()) continue;
        submitUrb(slot);
    }
}

void UsbIsoStream::submitFeedback() {
    if (feedback_ == nullptr || feedbackDisabled_.load()) return;
    usbdevfs_urb* urb = feedback_->urb;
    urb->type = USBDEVFS_URB_TYPE_ISO;
    urb->endpoint = config_.feedbackEndpoint;
    urb->status = 0;
    urb->flags = USBDEVFS_URB_ISO_ASAP;
    urb->buffer = feedback_->buffer;
    urb->buffer_length = feedback_->bufferBytes;
    urb->actual_length = 0;
    urb->start_frame = 0;
    urb->number_of_packets = 1;
    urb->error_count = 0;
    urb->signr = 0;
    urb->usercontext = nullptr;
    urb->iso_frame_desc[0].length = static_cast<unsigned int>(urb->buffer_length);
    urb->iso_frame_desc[0].actual_length = 0;
    urb->iso_frame_desc[0].status = 0;
    if (ioctl(fd_, USBDEVFS_SUBMITURB, urb) < 0) {
        const int code = errno;
        // 反馈端点提交不上不必终止整条流：它只是自适应时钟的跟随手段，缺了包长退回标称值而已。
        // 但**不能就此释放它**——停机路径可能正拿它的指针去撤 URB，故只作废、留着内存
        if (isFatalSubmitError(code)) {
            feedbackDisabled_ = true;
        }
        return;
    }
    inFlightCount_.fetch_add(1);
}

uint32_t UsbIsoStream::nextPacketFrames() {
    uint32_t nominal = nominalQ16_.load();
    const uint32_t measured = feedbackQ16_.load();
    if (measured != 0) {
        // 一阶平滑：直接把包长切到反馈值会让每包帧数跳变，听起来是周期性的时基抖动
        nominal = (nominal * 7 + measured) / 8;
        nominalQ16_.store(nominal);
    }
    phase_ += nominal;
    const uint32_t frames = phase_ >> 16;
    phase_ &= 0xFFFF;
    return std::min(frames, maxFramesPerPacket_);
}

void UsbIsoStream::onFeedback(const uint8_t* data, int length) {
    if (length < 3) return;
    uint64_t value = length >= 4 ? (readU32(data) & 0x0FFFFFFFu) : readU24(data);
    // 设备在时钟锁定前恒发 0，此时不能据此调整包长
    if (value == 0) return;
    // 全速设备按 10.14 上报，统一折算到 16.16
    if (!highSpeed_) value <<= 2;
    const uint64_t nominal = nominalQ16_.load();
    if (nominal == 0) return;
    if (feedbackShift_ == kUnknownShift) {
        // 部分设备按另一速度的格式上报，故先找出能把值落到标称附近的位移，与内核驱动同口径
        int shift = 0;
        while (value < nominal - nominal / 4 && shift < 8) {
            value <<= 1;
            ++shift;
        }
        while (value > nominal + nominal / 2 && shift > -8) {
            value >>= 1;
            --shift;
        }
        feedbackShift_ = shift;
    } else if (feedbackShift_ >= 0) {
        value <<= feedbackShift_;
    } else {
        value >>= -feedbackShift_;
    }
    // 偏离标称八分之一以上者一律丢弃：这类值通常来自拔插或设备重启的瞬态
    if (value < nominal - nominal / 8 || value > nominal + nominal / 8) return;
    feedbackQ16_.store(uint32_t(value));
}

size_t UsbIsoStream::ringUsed() const {
    // 写位置只由播放线程推进、读位置只由回收线程推进，两个量各自单调，差值即存量。
    // 读位置可能已被 flushRing 推到写位置之前（两线程并发），故按有符号语义取零
    const size_t write = ringWrite_.load(std::memory_order_acquire);
    const size_t read = ringRead_.load(std::memory_order_acquire);
    return write > read ? write - read : 0;
}

int32_t UsbIsoStream::fadeFramesForMs(int ms) const {
    const int32_t frames = int32_t(int64_t(config_.sampleRate) * ms / 1000);
    return frames > 0 ? frames : 1;
}

int32_t UsbIsoStream::fadeFrames() const {
    return fadeFramesForMs(kPauseFadeMs);
}

void UsbIsoStream::beginPauseFade() {
    if (!running_.load() || fadeBuffer_ == nullptr) return;
    // 上一段尾巴还没送完就不叠加
    if (fadeConsumed_.load(std::memory_order_acquire) <
        fadePublished_.load(std::memory_order_acquire)) {
        return;
    }
    const size_t frameBytes = size_t(config_.frameBytes);
    const int32_t subslot = config_.subslotBytes;
    if (frameBytes == 0 || subslot == 0) return;
    size_t wanted = size_t(fadeFrames()) * frameBytes;
    if (wanted > fadeBufferBytes_) wanted = fadeBufferBytes_;
    const size_t usable = std::min(wanted, ringUsed()) / frameBytes * frameBytes;
    const size_t count = usable / frameBytes;
    if (count < 2) return;
    // 从读位置复制：这一段在写位置之前，不会被生产者改写
    const size_t read = ringRead_.load(std::memory_order_relaxed);
    const size_t start = read % ringBytes_;
    const size_t first = std::min(usable, ringBytes_ - start);
    std::memcpy(fadeBuffer_, ring_ + start, first);
    if (first < usable) std::memcpy(fadeBuffer_ + first, ring_, usable - first);
    const int32_t channels = config_.frameBytes / subslot;
    for (size_t frame = 0; frame < count; ++frame) {
        // 首帧原值、末帧到零：与在飞段相接处不产生阶跃
        const int64_t gainQ15 = 32767 - int64_t(32767) * int64_t(frame) / int64_t(count - 1);
        uint8_t* base = fadeBuffer_ + frame * frameBytes;
        for (int32_t channel = 0; channel < channels; ++channel) {
            scaleFadeSample(base + size_t(channel) * size_t(subslot), int32_t(gainQ15));
        }
    }
    // 这段音频已经复制出来，环里不必再留：否则恢复播放时会重复这一小段
    advanceRingRead(read + usable);
    fadeConsumed_.store(0, std::memory_order_relaxed);
    // 释放语义：斜坡先写完，回收线程才会看到新的发布量
    fadePublished_.store(count * frameBytes, std::memory_order_release);
}

size_t UsbIsoStream::takeFade(uint8_t* destination, size_t bytes) {
    const size_t published = fadePublished_.load(std::memory_order_acquire);
    const size_t consumed = fadeConsumed_.load(std::memory_order_relaxed);
    if (consumed >= published) return 0;
    const size_t take = std::min(bytes, published - consumed);
    std::memcpy(destination, fadeBuffer_ + consumed, take);
    fadeConsumed_.store(consumed + take, std::memory_order_release);
    return take;
}

void UsbIsoStream::applyFadeIn(uint8_t* data, size_t bytes) {
    int32_t remaining = fadeInRemaining_.load(std::memory_order_acquire);
    if (remaining <= 0) return;
    const size_t frameBytes = size_t(config_.frameBytes);
    const int32_t subslot = config_.subslotBytes;
    if (frameBytes == 0 || subslot == 0) return;
    const int32_t channels = config_.frameBytes / subslot;
    const int32_t total = std::max(1, fadeInTotal_);
    const size_t frames = bytes / frameBytes;
    for (size_t frame = 0; frame < frames && remaining > 0; ++frame) {
        int32_t gainQ15 = 32767 - int32_t(int64_t(32767) * int64_t(remaining) / total);
        if (gainQ15 < 0) gainQ15 = 0;
        uint8_t* base = data + frame * frameBytes;
        for (int32_t channel = 0; channel < channels; ++channel) {
            scaleFadeSample(base + size_t(channel) * size_t(subslot), gainQ15);
        }
        --remaining;
    }
    fadeInRemaining_.store(remaining, std::memory_order_release);
}

void UsbIsoStream::scaleFadeSample(uint8_t* sample, int32_t gainQ15) const {
    const int subslot = config_.subslotBytes;
    const int skip = 4 - subslot;
    uint32_t aligned = 0;
    for (int i = 0; i < subslot; ++i) {
        aligned |= uint32_t(sample[i]) << (8 * (skip + i));
    }
    const int64_t scaled = (int64_t(static_cast<int32_t>(aligned)) * int64_t(gainQ15)) >> 15;
    const int32_t value = static_cast<int32_t>(scaled);
    for (int i = 0; i < subslot; ++i) {
        sample[i] = uint8_t((uint32_t(value) >> (8 * (skip + i))) & 0xFF);
    }
}

size_t UsbIsoStream::readRing(uint8_t* destination, size_t bytes) {
    // 获取语义：读到写位置即表示生产者在此之前写入的数据已可见
    const size_t write = ringWrite_.load(std::memory_order_acquire);
    const size_t read = ringRead_.load(std::memory_order_relaxed);
    // 两条 load 之间可能被 flushRing 插入，把读位置推到本快照的写位置之前。此时差值为负，
    // 按无符号相减会得到一个巨大的可读量，读位置随即被推到写位置之前且无法回退——环记账从此错位。
    // 宁可这一轮不取，下一轮自然对齐
    if (write <= read) return 0;
    const size_t take = std::min(bytes, write - read);
    if (take == 0) return 0;
    const size_t tail = read % ringBytes_;
    const size_t first = std::min(take, ringBytes_ - tail);
    memcpy(destination, ring_ + tail, first);
    const size_t second = take - first;
    if (second > 0) memcpy(destination + first, ring_, second);
    // 释放语义：先把数据取完再推进读位置，生产者据此判断哪一段已经可以覆盖
    advanceRingRead(read + take);
    // 腾出了空间，唤醒可能在等环的播放线程。通知**不加锁**：回收线程一次也不该碰播放线程的等待设施，
    // 那正是本层去锁的目的；调用方的等待带超时，偶发漏通知至多让它多等一个超时
    pthread_cond_signal(&ringCv_);
    return take;
}

void UsbIsoStream::advanceRingRead(size_t target) {
    size_t read = ringRead_.load(std::memory_order_relaxed);
    while (read < target &&
           !ringRead_.compare_exchange_weak(
               read, target, std::memory_order_release, std::memory_order_relaxed)) {
        // 比较失败时 read 已被更新为当前值，循环条件据此重新判定：被另一方推得更远即无需再推进
    }
}
