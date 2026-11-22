"""Repairs MMD-GLB skirt binding without touching meshes or the bind pose.

Two failure shapes come out of MMD exports:

* a *static* bone under the scene root (``neutral_bone``) that carries most of the skirt's skin
  weights, so the skirt keeps standing while the body animates and lies down;
* a skirt skinned rigidly to a chest bone (``上半身``), so it swings around the chest joint
  instead of hanging from the pelvis.

Both are fixed here by re-binding, never by moving geometry:

* ``--reparent bone=parent`` moves a node under another node while preserving its world rest
  transform. Skinning is ``worldJoint * inverseBindMatrix`` and the inverse bind comes from the
  file, so an unchanged world rest pose renders byte-identically.
* ``--reweight meshNode:fromBone=toBone`` rewrites the mesh's ``JOINTS_0`` slot references. At
  rest any joint maps to identity, so the bind pose is unchanged; during animation the vertices
  follow the new bone.

Usage:
  python tools/glb_skirt_fix.py --glb run/models/soyo.glb --out build/soyo-fixed.glb \
      --reparent neutral_bone=下半身
  python tools/glb_skirt_fix.py --glb run/models/saki.glb --out build/saki-fixed.glb \
      --reweight clo.005:上半身=下半身
"""

import argparse
import json
import struct
import sys

import numpy as np

GLB_MAGIC = 0x46546C67
CHUNK_JSON = 0x4E4F534A
CHUNK_BIN = 0x004E4942

COMPONENT = {5120: ('b', 1), 5121: ('B', 1), 5122: ('h', 2), 5123: ('H', 2), 5125: ('I', 4), 5126: ('f', 4)}
TYPE_SIZE = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT2': 4, 'MAT3': 9, 'MAT4': 16}


def load_glb(path):
    data = open(path, 'rb').read()
    magic, version, length = struct.unpack_from('<III', data, 0)
    if magic != GLB_MAGIC:
        raise SystemExit(f'{path}: not a GLB (magic=0x{magic:08x})')
    gltf = None
    bin_chunk = b''
    chunks = []
    off = 12
    while off < length:
        clen, ctype = struct.unpack_from('<II', data, off)
        chunk = data[off + 8:off + 8 + clen]
        chunks.append((ctype, chunk))
        if ctype == CHUNK_JSON:
            gltf = json.loads(chunk.decode('utf-8'))
        elif ctype == CHUNK_BIN:
            bin_chunk = chunk
        off += 8 + clen
    if gltf is None:
        raise SystemExit(f'{path}: no JSON chunk')
    return gltf, bytearray(bin_chunk), chunks


def save_glb(path, gltf, bin_chunk, chunks):
    payload = json.dumps(gltf, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    payload += b' ' * ((4 - len(payload) % 4) % 4)
    bin_out = bytes(bin_chunk)
    bin_out += b'\x00' * ((4 - len(bin_out) % 4) % 4)
    total = 12 + 8 + len(payload) + (8 + len(bin_out) if bin_out else 0)
    out = bytearray()
    out += struct.pack('<III', GLB_MAGIC, 2, total)
    out += struct.pack('<II', len(payload), CHUNK_JSON)
    out += payload
    if bin_out:
        out += struct.pack('<II', len(bin_out), CHUNK_BIN)
        out += bin_out
    with open(path, 'wb') as handle:
        handle.write(out)


def node_matrix(node):
    """Local TRS/matrix as a 4x4 float64 matrix (glTF: translation, rotation xyzw, scale)."""
    if 'matrix' in node:
        return np.array(node['matrix'], dtype=np.float64).reshape(4, 4).T
    m = np.eye(4)
    t = node.get('translation', [0.0, 0.0, 0.0])
    r = node.get('rotation', [0.0, 0.0, 0.0, 1.0])
    s = node.get('scale', [1.0, 1.0, 1.0])
    x, y, z, w = r
    rot = np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ])
    m[:3, :3] = rot * np.array(s)[None, :]
    m[:3, 3] = t
    return m


def decompose(m):
    """4x4 matrix -> (translation, quaternion xyzw, scale), glTF friendly."""
    t = m[:3, 3]
    basis = m[:3, :3].copy()
    scale = np.array([np.linalg.norm(basis[:, i]) for i in range(3)])
    if np.linalg.det(basis) < 0:
        scale[0] = -scale[0]
    for i in range(3):
        if scale[i] != 0:
            basis[:, i] /= scale[i]
    # Gram-Schmidt keeps the quaternion well-formed when the matrix carries shear.
    x = basis[:, 0] / (np.linalg.norm(basis[:, 0]) or 1)
    y = basis[:, 1] - x * np.dot(x, basis[:, 1])
    y /= (np.linalg.norm(y) or 1)
    z = np.cross(x, y)
    rot = np.column_stack([x, y, z])
    trace = rot[0, 0] + rot[1, 1] + rot[2, 2]
    if trace > 0:
        s = np.sqrt(trace + 1.0) * 2
        q = [(rot[2, 1] - rot[1, 2]) / s, (rot[0, 2] - rot[2, 0]) / s, (rot[1, 0] - rot[0, 1]) / s, 0.25 * s]
    elif rot[0, 0] > rot[1, 1] and rot[0, 0] > rot[2, 2]:
        s = np.sqrt(1.0 + rot[0, 0] - rot[1, 1] - rot[2, 2]) * 2
        q = [0.25 * s, (rot[0, 1] + rot[1, 0]) / s, (rot[0, 2] + rot[2, 0]) / s, (rot[2, 1] - rot[1, 2]) / s]
    elif rot[1, 1] > rot[2, 2]:
        s = np.sqrt(1.0 + rot[1, 1] - rot[0, 0] - rot[2, 2]) * 2
        q = [(rot[0, 1] + rot[1, 0]) / s, 0.25 * s, (rot[1, 2] + rot[2, 1]) / s, (rot[0, 2] - rot[2, 0]) / s]
    else:
        s = np.sqrt(1.0 + rot[2, 2] - rot[0, 0] - rot[1, 1]) * 2
        q = [(rot[0, 2] + rot[2, 0]) / s, (rot[1, 2] + rot[2, 1]) / s, 0.25 * s, (rot[1, 0] - rot[0, 1]) / s]
    q = np.array(q, dtype=np.float64)
    q /= np.linalg.norm(q)
    if q[3] < 0:
        q = -q
    return t, q, scale


def world_matrices(gltf):
    nodes = gltf['nodes']
    parent = {}
    for i, n in enumerate(nodes):
        for c in n.get('children', []):
            parent[c] = i
    world = {}

    def compute(i):
        if i not in world:
            m = node_matrix(nodes[i])
            world[i] = compute(parent[i]) @ m if i in parent else m
        return world[i]

    for i in range(len(nodes)):
        compute(i)
    return world, parent


def find_node(gltf, name):
    hits = [i for i, n in enumerate(gltf['nodes']) if n.get('name') == name]
    if len(hits) != 1:
        raise SystemExit(f'expected exactly one node named {name!r}, found {len(hits)}')
    return hits[0]


def ancestors(parent, index):
    out = set()
    cursor = parent.get(index)
    while cursor is not None:
        out.add(cursor)
        cursor = parent.get(cursor)
    return out


def reparent(gltf, bone_name, parent_name):
    bone = find_node(gltf, bone_name)
    new_parent = find_node(gltf, parent_name)
    world, parent = world_matrices(gltf)
    if new_parent in ancestors(parent, bone) or new_parent == bone:
        raise SystemExit(f'cannot reparent {bone_name} under its own descendant {parent_name}')
    if parent.get(bone) == new_parent:
        print(f'reparent   = {bone_name} is already under {parent_name}, skipped')
        return

    old_parent = parent.get(bone)
    if old_parent is not None:
        gltf['nodes'][old_parent]['children'] = [c for c in gltf['nodes'][old_parent]['children'] if c != bone]
    else:
        for scene in gltf.get('scenes', []):
            scene['nodes'] = [c for c in scene.get('nodes', []) if c != bone]

    local = np.linalg.inv(world[new_parent]) @ world[bone]
    t, q, s = decompose(local)
    node = gltf['nodes'][bone]
    node.pop('matrix', None)
    node['translation'] = [float(v) for v in t]
    node['rotation'] = [float(v) for v in q]
    node['scale'] = [float(v) for v in s]
    gltf['nodes'][new_parent].setdefault('children', []).append(bone)
    print(f'reparent   = {bone_name} -> {parent_name} (rest world preserved)')


def accessor_layout(gltf, index):
    accessor = gltf['accessors'][index]
    view = gltf['bufferViews'][accessor['bufferView']]
    fmt, size = COMPONENT[accessor['componentType']]
    components = TYPE_SIZE[accessor['type']]
    start = view.get('byteOffset', 0) + accessor.get('byteOffset', 0)
    stride = view.get('byteStride') or size * components
    return accessor, start, stride, fmt, size, components


def reweight(gltf, bin_chunk, node_name, from_bone, to_bone):
    node_index = find_node(gltf, node_name)
    node = gltf['nodes'][node_index]
    if 'mesh' not in node or 'skin' not in node:
        raise SystemExit(f'node {node_name!r} is not a skinned mesh node')
    skin = gltf['skins'][node['skin']]
    joints = skin['joints']
    from_node = find_node(gltf, from_bone)
    to_node = find_node(gltf, to_bone)
    from_slot = joints.index(from_node)
    to_slot = joints.index(to_node)
    print(f'reweight   = {node_name}: joint slot {from_slot} ({from_bone}) -> {to_slot} ({to_bone})')

    changed = 0
    for primitive in gltf['meshes'][node['mesh']]['primitives']:
        attrs = primitive['attributes']
        if 'JOINTS_0' not in attrs:
            raise SystemExit(f'mesh {node_name!r} has a primitive without JOINTS_0')
        accessor, start, stride, fmt, size, components = accessor_layout(gltf, attrs['JOINTS_0'])
        limit = 255 if fmt == 'B' else 65535
        if to_slot > limit:
            raise SystemExit(
                f'joint slot {to_slot} ({to_bone}) does not fit this mesh\'s JOINTS_0 ({fmt}); '
                f'pick a joint whose slot is <= {limit}, e.g. 腰'
            )
        for i in range(accessor['count']):
            base = start + i * stride
            slots = struct.unpack_from('<' + fmt * components, bin_chunk, base)
            if from_slot not in slots:
                continue
            slots = tuple(to_slot if slot == from_slot else slot for slot in slots)
            struct.pack_into('<' + fmt * components, bin_chunk, base, *slots)
            changed += 1

        # A second joint set would need the same remap; MMD exports use one.
        if 'JOINTS_1' in attrs:
            print('warning    = JOINTS_1 present, only JOINTS_0 was remapped')
    print(f'reweight   = {changed} vertices rebound')


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--glb', required=True)
    parser.add_argument('--out', required=True)
    parser.add_argument('--reparent', action='append', default=[], metavar='bone=parent')
    parser.add_argument('--reweight', action='append', default=[], metavar='meshNode:fromBone=toBone')
    args = parser.parse_args()

    gltf, bin_chunk, chunks = load_glb(args.glb)
    for spec in args.reparent:
        bone, _, parent_name = spec.partition('=')
        reparent(gltf, bone.strip(), parent_name.strip())
    for spec in args.reweight:
        mesh_node, _, mapping = spec.partition(':')
        from_bone, _, to_bone = mapping.partition('=')
        reweight(gltf, bin_chunk, mesh_node.strip(), from_bone.strip(), to_bone.strip())

    save_glb(args.out, gltf, bin_chunk, chunks)
    print(f'written    = {args.out}')


if __name__ == '__main__':
    main()