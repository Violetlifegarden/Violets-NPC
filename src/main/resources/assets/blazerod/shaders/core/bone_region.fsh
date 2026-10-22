#version 150

#moj_import <blazerod:fog.glsl>

flat in int boneIndex;
in vec3 viewPosition;

in float sphericalVertexDistance;
in float cylindricalVertexDistance;

out vec4 fragColor;

// Same golden-ratio hue walk the editor uses for its bone swatches, so a highlighted tree row and the mesh
// region it controls always share a colour.
vec3 boneColor(int index) {
    float hue = fract(float(index) * 0.618033988749895 + 0.13);
    return 0.5 + 0.5 * cos(6.28318530718 * (hue + vec3(0.0, 0.33, 0.67)));
}

void main() {
    // Faceted shading from screen-space derivatives: enough shape cue to read limbs without needing a
    // normal attribute (the vertex layout differs between materials and some carry no normal at all).
    vec3 normal = normalize(cross(dFdx(viewPosition), dFdy(viewPosition)));
    float shade = 0.65 + 0.35 * abs(dot(normal, normalize(vec3(0.35, 0.55, 0.75))));
    vec3 base = boneIndex < 0 ? vec3(0.7) : boneColor(boneIndex);
    vec4 color = vec4(base * shade, 0.82);
    fragColor = apply_fog(
        color,
        sphericalVertexDistance,
        cylindricalVertexDistance,
        FogEnvironmentalStart,
        FogEnvironmentalEnd,
        FogRenderDistanceStart,
        FogRenderDistanceEnd,
        FogColor
    );
}
