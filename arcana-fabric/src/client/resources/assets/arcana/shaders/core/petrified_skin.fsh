#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexPerFaceColorBack;
layout(location = 3) in vec4 vertexPerFaceColorFront;
layout(location = 4) in vec4 lightMapColor;
layout(location = 6) in vec2 texCoord0;
layout(location = 0) out vec4 fragColor;

float grain(vec2 p) {
    vec2 cell = floor(p);
    vec2 blend = smoothstep(0.0, 1.0, fract(p));
    vec4 phase = dot(cell, vec2(127.1, 311.7)) + vec4(0.0, 127.1, 311.7, 438.8);
    vec4 shade = fract(sin(phase) * 43758.5453);
    return mix(mix(shade.x, shade.y, blend.x), mix(shade.z, shade.w, blend.x), blend.y);
}

void main() {
    vec4 skin = texture(Sampler0, texCoord0);
    if (skin.a < 0.1) discard;

    // Keep the skin's contrast and tiny details while removing saturated pigment.
    vec3 luminance = vec3(0.2126, 0.7152, 0.0722);
    float relief = dot(skin.rgb, luminance) * 0.84 + max(max(skin.r, skin.g), skin.b) * 0.16;
    vec2 mineral = texCoord0 * 185.0;
    float mottling = (grain(mineral * 0.13) - 0.5) * 0.12;
    float fineGrain = (grain(mineral) - 0.5) * 0.12 / (1.0 + length(fwidth(mineral)));
    float vein = 1.0 - smoothstep(0.007, 0.024, abs(grain(mineral * 0.045 + vec2(13.0, 6.0)) - 0.58));
    float gray = 0.28 + 0.64 * relief + mottling + fineGrain - 0.045 * vein;
    vec3 normalLight = gl_FrontFacing ? vertexPerFaceColorFront.rgb : vertexPerFaceColorBack.rgb;
    float light = dot(normalLight * ColorModulator.rgb, luminance);
    vec4 color = vec4(gray * vec3(0.98, 0.99, 1.0) * light * lightMapColor.rgb, 1.0);
    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart,
        FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
