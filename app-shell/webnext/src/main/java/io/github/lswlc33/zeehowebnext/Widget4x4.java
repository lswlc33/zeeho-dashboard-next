package io.github.lswlc33.zeehowebnext;

/**
 * 「车辆状态」微件 provider：4×4。
 *
 * 2026-10-20 起**只注册 4 个尺寸**（原来 4 尺寸 × 黑白 = 8 个）。
 * 深浅不再靠装两套 provider 区分——设置里选了就按选的画，没选就跟随系统深浅。
 * 这样选择器里每个尺寸只出现一次，用户不用纠结装黑版还是白版。
 */
public final class Widget4x4 extends BaseWidget {
    @Override WidgetTheme.Size nominal() { return WidgetTheme.Size.W4x4; }
}
