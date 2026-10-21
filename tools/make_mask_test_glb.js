// Builds test-models/mask_test.glb, a two-quad probe for glTF alphaMode MASK.
//
//  - Quad 1 (left)  : OPAQUE, a solid blue 1x1 texture. Control for "did anything draw at all".
//  - Quad 2 (right) : MASK, alphaCutoff 0.5, a 2x1 texture whose left texel is opaque red and right texel is
//                     fully transparent green. A working cutout renders only the red half (and discards the green
//                     half to the background); without it the whole quad shows red + green.
//
// The MASK quad is deliberately the second primitive: the offscreen tool's first draw samples a light map that is
// not uploaded yet, so it always comes out black, and a probe must not confuse that with a broken cutout.
//
// Run: node tools/make_mask_test_glb.js
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

function crc32(buf) {
    let table = crc32.table;
    if (!table) {
        table = crc32.table = new Int32Array(256);
        for (let n = 0; n < 256; n++) {
            let c = n;
            for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
            table[n] = c;
        }
    }
    let crc = -1;
    for (let i = 0; i < buf.length; i++) crc = (crc >>> 8) ^ table[(crc ^ buf[i]) & 0xff];
    return (crc ^ -1) >>> 0;
}

function chunk(type, data) {
    const length = Buffer.alloc(4);
    length.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([length, body, crc]);
}

/** RGBA PNG with filter type 0 on every scanline. */
function png(width, height, rgba) {
    const ihdr = Buffer.alloc(13);
    ihdr.writeUInt32BE(width, 0);
    ihdr.writeUInt32BE(height, 4);
    ihdr[8] = 8;   // bit depth
    ihdr[9] = 6;   // colour type RGBA
    const raw = Buffer.alloc(height * (1 + width * 4));
    for (let y = 0; y < height; y++) {
        const row = y * (1 + width * 4);
        raw[row] = 0;
        rgba.copy(raw, row + 1, y * width * 4, (y + 1) * width * 4);
    }
    return Buffer.concat([
        Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
        chunk('IHDR', ihdr),
        chunk('IDAT', zlib.deflateSync(raw)),
        chunk('IEND', Buffer.alloc(0)),
    ]);
}

const OPAQUE_RED = Buffer.from([255, 0, 0, 255]);
// Alpha 64/255: above the shader's "fully transparent" early-out, below the 0.5 cutoff, so only the MASK
// path can discard it.
const CLEAR_GREEN = Buffer.from([0, 255, 0, 64]);
const OPAQUE_BLUE = Buffer.from([0, 0, 255, 255]);
const maskImage = png(2, 1, Buffer.concat([OPAQUE_RED, CLEAR_GREEN]));
const controlImage = png(1, 1, OPAQUE_BLUE);

// Two 1x1 quads facing +Z, centred at y=0.9 so the offscreen camera's default framing sees them.
const positions = [
    -1.1, 0.4, 0, -0.1, 0.4, 0, -0.1, 1.4, 0, -1.1, 1.4, 0,
    0.1, 0.4, 0, 1.1, 0.4, 0, 1.1, 1.4, 0, 0.1, 1.4, 0,
];
const normals = new Array(8).fill([0, 0, 1]).flat();
const uvs = [0, 0, 1, 0, 1, 1, 0, 1, 0, 0, 1, 0, 1, 1, 0, 1];
const indices = [0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7];

const parts = [];
let offset = 0;
function add(buffer) {
    const start = offset;
    parts.push(buffer);
    offset += buffer.length;
    const pad = (4 - (buffer.length % 4)) % 4;
    if (pad) {
        parts.push(Buffer.alloc(pad));
        offset += pad;
    }
    return { byteOffset: start, byteLength: buffer.length };
}
const f32 = (values) => {
    const b = Buffer.alloc(values.length * 4);
    values.forEach((v, i) => b.writeFloatLE(v, i * 4));
    return b;
};
const positionView = add(f32(positions));
const normalView = add(f32(normals));
const uvView = add(f32(uvs));
const indexView = add(Buffer.from(new Uint16Array(indices).buffer));
const maskImageView = add(maskImage);
const controlImageView = add(controlImage);
const bin = Buffer.concat(parts);

const json = {
    asset: { version: '2.0', generator: 'glbrender mask_test' },
    scene: 0,
    scenes: [{ nodes: [0] }],
    nodes: [{ mesh: 0 }],
    meshes: [{
        primitives: [
            {
                attributes: { POSITION: 0, NORMAL: 1, TEXCOORD_0: 2 },
                indices: 3, material: 1,
            },
            {
                attributes: { POSITION: 0, NORMAL: 1, TEXCOORD_0: 2 },
                indices: 4, material: 0,
            },
        ],
    }],
    materials: [
        {
            name: 'mask',
            pbrMetallicRoughness: { baseColorTexture: { index: 0 }, metallicFactor: 0, roughnessFactor: 1 },
            alphaMode: 'MASK',
            alphaCutoff: 0.5,
        },
        {
            name: 'control',
            pbrMetallicRoughness: { baseColorTexture: { index: 1 }, metallicFactor: 0, roughnessFactor: 1 },
        },
    ],
    textures: [{ sampler: 0, source: 0 }, { sampler: 0, source: 1 }],
    images: [{ bufferView: 4, mimeType: 'image/png' }, { bufferView: 5, mimeType: 'image/png' }],
    // NEAREST, clamped: the 2x1 probe must look up exact texels, not a filtered average of red and clear green.
    samplers: [{ magFilter: 9728, minFilter: 9728, wrapS: 33071, wrapT: 33071 }],
    accessors: [
        {
            bufferView: 0, componentType: 5126, count: 8, type: 'VEC3',
            min: [-1.1, 0.4, 0], max: [1.1, 1.4, 0],
        },
        { bufferView: 1, componentType: 5126, count: 8, type: 'VEC3' },
        { bufferView: 2, componentType: 5126, count: 8, type: 'VEC2' },
        { bufferView: 3, componentType: 5123, count: 6, type: 'SCALAR' },
        { bufferView: 3, byteOffset: 12, componentType: 5123, count: 6, type: 'SCALAR' },
    ],
    bufferViews: [
        { buffer: 0, ...positionView, target: 34962 },
        { buffer: 0, ...normalView, target: 34962 },
        { buffer: 0, ...uvView, target: 34962 },
        { buffer: 0, ...indexView, target: 34963 },
        { buffer: 0, ...maskImageView },
        { buffer: 0, ...controlImageView },
    ],
    buffers: [{ byteLength: bin.length }],
};

let jsonBytes = Buffer.from(JSON.stringify(json), 'utf8');
const jsonPad = (4 - (jsonBytes.length % 4)) % 4;
if (jsonPad) jsonBytes = Buffer.concat([jsonBytes, Buffer.alloc(jsonPad, 0x20)]);

const header = Buffer.alloc(12);
header.writeUInt32LE(0x46546c67, 0);
header.writeUInt32LE(2, 4);
header.writeUInt32LE(12 + 8 + jsonBytes.length + 8 + bin.length, 8);
const jsonChunk = Buffer.alloc(8);
jsonChunk.writeUInt32LE(jsonBytes.length, 0);
jsonChunk.writeUInt32LE(0x4e4f534a, 4);
const binChunk = Buffer.alloc(8);
binChunk.writeUInt32LE(bin.length, 0);
binChunk.writeUInt32LE(0x004e4942, 4);

const out = path.join(__dirname, '..', 'test-models', 'mask_test.glb');
fs.writeFileSync(out, Buffer.concat([header, jsonChunk, jsonBytes, binChunk, bin]));
console.log(`wrote ${out} (${fs.statSync(out).size} bytes)`);
