#version 120

// 与顶点阶段共用 GLSL 1.20 的主颜色通道，保留非预乘颜色和低透明度裁剪。
void main(void) {
    if (gl_Color.a <= 0.0039) {
        discard;
    }
    gl_FragColor = gl_Color;
}
