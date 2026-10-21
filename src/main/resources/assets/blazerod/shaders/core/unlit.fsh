#version 150

#moj_import <blazerod:fog.glsl>

uniform sampler2D SamplerBaseColor;

layout(std140) uniform UnlitData {
    vec4 BaseColor;
    float AlphaCutoff;
};

in float sphericalVertexDistance;
in float cylindricalVertexDistance;

in vec4 vertexColor;
in vec4 lightMapColor;
in vec4 overlayColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    vec4 color = texture(SamplerBaseColor, texCoord0);
    color *= vertexColor * BaseColor;
    // glTF MASK: the tested alpha is the texture alpha times the base color factor.
#ifdef ALPHA_MASK
    if (color.a < AlphaCutoff) {
        discard;
    }
#endif
    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
    color *= lightMapColor;
    if (color.a == 0.0) {
        discard;
    }
    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
