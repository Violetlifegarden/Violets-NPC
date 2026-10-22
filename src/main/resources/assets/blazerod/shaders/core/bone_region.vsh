#version 150

// Debug view for authoring: every vertex reports the joint that owns it, so the fragment stage can paint
// each bone's skin region a distinct flat colour. Kept separate from the material shaders because it needs
// no textures at all and its only output is the region id.

#moj_import <blazerod:instance.glsl>
#moj_import <blazerod:skin.glsl>
#moj_import <blazerod:morph.glsl>
#moj_import <blazerod:fog.glsl>
#moj_import <blazerod:projection.glsl>

in vec3 Position;

out vec3 viewPosition;
out float sphericalVertexDistance;
out float cylindricalVertexDistance;
// One id per triangle (flat) rather than an interpolated blend: the seam between two bones stays a crisp
// boundary instead of a gradient, which is the whole point of the view.
flat out int boneIndex;

void main() {
    instance_t instance = get_instance();

    vec3 position = GET_MORPHED_VERTEX_POSITION(Position);
    vec4 skinned = GET_SKINNED_VERTEX_POSITION(vec4(position, 1.0));
    vec4 view = ViewMatrix * instance.model_mat * skinned;

    viewPosition = view.xyz;
    gl_Position = ProjMat * view;

    sphericalVertexDistance = fog_spherical_distance(position);
    cylindricalVertexDistance = fog_cylindrical_distance(position);

#ifdef SKINNED
    int dominant = Joint.x;
    float best = Weight.x;
    if (Weight.y > best) {
        best = Weight.y;
        dominant = Joint.y;
    }
    if (Weight.z > best) {
        best = Weight.z;
        dominant = Joint.z;
    }
    if (Weight.w > best) {
        dominant = Joint.w;
    }
    boneIndex = dominant;
#else
    // Unskinned geometry has no bone to report; the fragment stage paints it neutral grey.
    boneIndex = -1;
#endif
}
