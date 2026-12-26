package com.yichao.evilgodxu.core.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

// 界面尺度令牌：形状、间距、透明度与动效统一取值
// 圆角按容器层级分档
object AppShape {
    /** 设置分组卡片、对话框与歌单卡片等外层容器 */
    val Container = RoundedCornerShape(12.dp)

    /** 列表行、快捷开关与播放面板内的紧凑条目卡片 */
    val Option = RoundedCornerShape(8.dp)

    /** 底部弹层上缘两角的小圆角矩形，底边贴合屏幕保持直角 */
    val SheetTop = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)

    /** 搜索框、输入框与按钮控件，保持矩形比例不取半高胶囊 */
    val Control = RoundedCornerShape(10.dp)

    /** 极小标记，如迷你播放器里的小封面 */
    val Micro = RoundedCornerShape(6.dp)

    /** 滑条、开关与音量浮层的圆角矩形滑块 */
    val Thumb = RoundedCornerShape(4.dp)

    /** 贴在轨道上的数值遮罩 */
    val Mask = RoundedCornerShape(2.dp)
}

// 间距以 4dp 为基准；6/10/14 仅行内微调
object AppSpacing {
    /** 分区标题的上方留白 */
    val SectionTop = 20.dp

    /** 分区标题与卡片之间的间距 */
    val SectionBottom = 10.dp

    /** 卡片内列表行的左右内边距 */
    val RowHorizontal = 16.dp

    /** 卡片内列表行的上下内边距 */
    val RowVertical = 12.dp

    /** 对话框内边距 */
    val Dialog = 16.dp

    /** 相邻元素的标准间隔 */
    val Gap = 8.dp
}

// 透明度只允许这几档
object AppAlpha {
    /** 次要文字与图标 */
    const val Secondary = 0.6f

    /** 禁用态 */
    const val Disabled = 0.4f

    /** 选中态叠加底色（配 primary） */
    const val Selected = 0.10f

    /** 浮层卡片不透明度，保对比度 */
    const val FloatingSurface = 0.96f

    /** 底部弹层在模糊背景帧上的基色覆盖度：透出封面色相，同时稳住正文对比 */
    const val ImmersiveSheet = 0.78f

    /** 对话框与小菜单的基色覆盖度：面积小，底色需更实 */
    const val ImmersiveDialog = 0.86f

    /** 沉浸面板内抬升条目叠加的前景色占比，深浅主题下分别呈浅灰与深灰内嵌块 */
    const val ImmersiveRaised = 0.06f

    /** 播放面板内关闭态开关的轨道与滑块强度，避免落成实心中性灰块 */
    const val SwitchUncheckedTrack = 0.16f
    const val SwitchUncheckedThumb = 0.68f

    /** 音量轨道未填充段的底色占比，与进度条同款主色薄铺 */
    const val VolumeTrackRest = 0.14f

    /** 对话框按钮统一底色（前景色薄铺） */
    const val DialogButtonSurface = 0.08f

    /** 自动混音提示呼吸低谷透明度，低谷仍保持可读 */
    const val AutoMixPulseMin = 0.35f
}

// 动效时长
object AppMotion {
    /** 标准转场：设置层级整宽位移、面板翻页与反馈浮层 */
    const val Standard = 350

    /** 开关滑块位移与颜色过渡 */
    const val SwitchToggle = 180

    /** 自动混音提示单程呼吸时长（往复一次约 2.2 秒） */
    const val AutoMixBreath = 1100
}
