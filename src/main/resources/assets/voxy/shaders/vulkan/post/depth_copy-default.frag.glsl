#version 460 core
layout(push_constant) uniform VoxyPushConstants {
    vec2 scaleFactor;
};

layout(binding = 0) uniform sampler2D depthTex;

in vec2 UV;
void main() {
    gl_FragDepth = texture(depthTex, UV*scaleFactor).r;
}
