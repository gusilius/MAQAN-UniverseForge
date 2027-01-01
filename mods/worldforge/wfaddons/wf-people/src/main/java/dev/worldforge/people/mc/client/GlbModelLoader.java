package dev.worldforge.people.mc.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Strict CPU-side glTF 2.0 binary reader for MAQAN NPC assets.
 *
 * This class intentionally performs no OpenGL calls: resource IO and binary validation
 * are separated from render-thread GPU upload. The returned arrays are ready for a
 * render-thread mesh uploader and never own a Character or Minecraft Entity.
 */
public final class GlbModelLoader {
    private static final int GLB_MAGIC = 0x46546C67;
    private static final int JSON_CHUNK = 0x4E4F534A;
    private static final int BIN_CHUNK = 0x004E4942;
    private static final int ARRAY_BUFFER = 34962;
    private static final int ELEMENT_ARRAY_BUFFER = 34963;

    private GlbModelLoader() {}

    public record Material(float[] baseColor, float metallic, float roughness, int baseColorTexture) {}
    public record MorphTarget(float[] positions, float[] normals) {}
    public record Primitive(float[] positions, float[] normals, float[] uv, int[] indices,
                            int[] joints, float[] weights, int[] joints1, float[] weights1,
                            List<MorphTarget> morphTargets, int material) {
        public Primitive(float[] positions, float[] normals, float[] uv, int[] indices,
                         int[] joints, float[] weights, int[] joints1, float[] weights1, int material) {
            this(positions, normals, uv, indices, joints, weights, joints1, weights1, List.of(), material);
        }
        public Primitive(float[] positions, float[] normals, float[] uv, int[] indices,
                         int[] joints, float[] weights, int material) {
            this(positions, normals, uv, indices, joints, weights, new int[0], new float[0], List.of(), material);
        }
    }
    public record Mesh(String name, List<Primitive> primitives, float[] weights) {
        public Mesh(String name, List<Primitive> primitives) { this(name, primitives, new float[0]); }
    }
    public record Node(String name, int mesh, int skin, int[] children,
                       float[] translation, float[] rotation, float[] scale, float[] matrix, float[] weights) {
        public Node(String name, int mesh, int skin, int[] children, float[] translation,
                    float[] rotation, float[] scale, float[] matrix) {
            this(name, mesh, skin, children, translation, rotation, scale, matrix, new float[0]);
        }
    }
    public record Skin(String name, int[] joints, float[] inverseBindMatrices, int skeleton) {}
    public record AnimationSampler(float[] times, float[] values, String interpolation, int components) {}
    public record AnimationChannel(int sampler, int node, String path) {}
    public record Animation(String name, List<AnimationSampler> samplers, List<AnimationChannel> channels) {}
    public record ImageAsset(String mimeType, byte[] data) {}
    public record Texture(int source, int sampler) {}
    public record Model(List<Mesh> meshes, List<Node> nodes, List<Skin> skins,
                        List<Material> materials, List<Texture> textures, List<ImageAsset> images,
                        List<Animation> animations, float durationSeconds, int vertexCount, int triangleCount) {}

    public static Model load(ResourceManager manager, NpcModelCatalog.Definition definition) throws IOException {
        Resource resource = manager.getResource(definition.model())
                .orElseThrow(() -> new IOException("Missing GLB resource: " + definition.model()));
        byte[] bytes;
        try (InputStream in = resource.open()) {
            bytes = readAll(in);
        }
        return decode(bytes);
    }

    public static Model decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 20) throw new IOException("GLB is shorter than its header");
        ByteBuffer input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (input.getInt(0) != GLB_MAGIC) throw new IOException("Invalid GLB magic");
        int version = input.getInt(4);
        long declaredLength = Integer.toUnsignedLong(input.getInt(8));
        if (version != 2) throw new IOException("Only GLB version 2 is supported; got " + version);
        if (declaredLength != bytes.length) throw new IOException("GLB length header does not match file size");

        JsonObject root = null;
        byte[] binary = null;
        int cursor = 12;
        while (cursor < bytes.length) {
            if (bytes.length - cursor < 8) throw new IOException("Truncated GLB chunk header");
            long chunkLengthLong = Integer.toUnsignedLong(input.getInt(cursor));
            int chunkType = input.getInt(cursor + 4);
            cursor += 8;
            if (chunkLengthLong > bytes.length - cursor) throw new IOException("GLB chunk exceeds file bounds");
            int chunkLength = (int) chunkLengthLong;
            if (chunkType == JSON_CHUNK) {
                if (root != null) throw new IOException("GLB contains multiple JSON chunks");
                String json = new String(bytes, cursor, chunkLength, StandardCharsets.UTF_8).stripTrailing();
                try { root = JsonParser.parseString(json).getAsJsonObject(); }
                catch (RuntimeException malformed) { throw new IOException("Malformed glTF JSON chunk", malformed); }
            } else if (chunkType == BIN_CHUNK && binary == null) {
                binary = new byte[chunkLength];
                System.arraycopy(bytes, cursor, binary, 0, chunkLength);
            }
            cursor += chunkLength;
        }
        if (root == null) throw new IOException("GLB has no JSON chunk");
        JsonObject asset = object(root, "asset");
        if (!"2.0".equals(string(asset, "version", "")))
            throw new IOException("glTF asset.version must be 2.0");

        JsonArray buffers = array(root, "buffers");
        if (buffers.size() > 1) throw new IOException("External/multiple GLB buffers are not supported");
        if (buffers.size() == 1) {
            JsonObject buffer = buffers.get(0).getAsJsonObject();
            if (buffer.has("uri")) throw new IOException("GLB runtime requires embedded buffer data (no URI)");
            int expected = integer(buffer, "byteLength", -1);
            if (expected < 0 || binary == null || binary.length < expected)
                throw new IOException("GLB BIN chunk is missing or shorter than buffers[0].byteLength");
        }
        Decoder decoder = new Decoder(root, binary == null ? new byte[0] : binary);
        return decoder.decode();
    }

    private static final class Decoder {
        private final JsonObject root;
        private final ByteBuffer bin;
        private final JsonArray views;
        private final JsonArray accessors;
        private int vertices;
        private int triangles;

        Decoder(JsonObject root, byte[] binary) {
            this.root = root;
            this.bin = ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN);
            this.views = array(root, "bufferViews");
            this.accessors = array(root, "accessors");
        }

        Model decode() throws IOException {
            List<Material> materials = decodeMaterials();
            List<Texture> textures = decodeTextures();
            List<ImageAsset> images = decodeImages();
            for (Texture texture : textures)
                if (texture.source() < 0 || texture.source() >= images.size())
                    throw new IOException("Texture image source index is out of range");
            for (Material material : materials)
                if (material.baseColorTexture() < -1 || material.baseColorTexture() >= textures.size())
                    throw new IOException("Material baseColorTexture index is out of range");
            List<Mesh> meshes = decodeMeshes(materials.size());
            List<Node> nodes = decodeNodes();
            List<Skin> skins = decodeSkins();
            validateScene(meshes, nodes, skins);
            List<Animation> animations = decodeAnimations(meshes);
            float duration = 0;
            for (Animation animation : animations)
                for (AnimationSampler sampler : animation.samplers())
                    for (float time : sampler.times()) duration = Math.max(duration, time);
            return new Model(List.copyOf(meshes), List.copyOf(nodes), List.copyOf(skins),
                    List.copyOf(materials), List.copyOf(textures), List.copyOf(images),
                    List.copyOf(animations), duration, vertices, triangles);
        }

        private List<Texture> decodeTextures() throws IOException {
            List<Texture> result = new ArrayList<>();
            for (JsonElement element : array(root, "textures")) {
                JsonObject texture = element.getAsJsonObject();
                int source = integer(texture, "source", -1);
                if (source < 0) throw new IOException("Texture must reference an image source");
                result.add(new Texture(source, integer(texture, "sampler", -1)));
            }
            return result;
        }

        private List<ImageAsset> decodeImages() throws IOException {
            List<ImageAsset> result = new ArrayList<>();
            for (JsonElement element : array(root, "images")) {
                JsonObject image = element.getAsJsonObject();
                String mime = string(image, "mimeType", "").toLowerCase(java.util.Locale.ROOT);
                byte[] data;
                if (image.has("bufferView")) {
                    if (!"image/png".equals(mime) && !"image/jpeg".equals(mime))
                        throw new IOException("Embedded GLB images must declare image/png or image/jpeg");
                    int viewIndex = integer(image, "bufferView", -1);
                    if (viewIndex < 0 || viewIndex >= views.size())
                        throw new IOException("Image bufferView is out of range");
                    JsonObject view = views.get(viewIndex).getAsJsonObject();
                    if (integer(view, "buffer", 0) != 0)
                        throw new IOException("Image references unsupported external buffer");
                    int offset = integer(view, "byteOffset", 0);
                    int length = integer(view, "byteLength", -1);
                    long end = (long) offset + length;
                    if (offset < 0 || length <= 0 || length > 16 * 1024 * 1024 || end > bin.capacity())
                        throw new IOException("Embedded image exceeds BIN bounds or size limit");
                    data = new byte[length];
                    ByteBuffer source = bin.duplicate();
                    source.position(offset);
                    source.get(data);
                } else if (string(image, "uri", "").startsWith("data:")) {
                    String uri = string(image, "uri", "");
                    int comma = uri.indexOf(',');
                    if (comma < 0) throw new IOException("Malformed image data URI");
                    String header = uri.substring(0, comma).toLowerCase(java.util.Locale.ROOT);
                    mime = header.contains("image/png") ? "image/png" : header.contains("image/jpeg") ? "image/jpeg" : "";
                    if (!header.endsWith(";base64") || mime.isEmpty())
                        throw new IOException("Only base64 PNG/JPEG image data URIs are supported");
                    try { data = java.util.Base64.getDecoder().decode(uri.substring(comma + 1)); }
                    catch (IllegalArgumentException invalid) { throw new IOException("Malformed base64 image URI", invalid); }
                    if (data.length == 0 || data.length > 16 * 1024 * 1024)
                        throw new IOException("Image data URI exceeds size limit");
                } else {
                    throw new IOException("Image must be embedded in GLB or use a base64 PNG/JPEG data URI");
                }
                result.add(new ImageAsset(mime, data));
            }
            return result;
        }

        private List<Material> decodeMaterials() throws IOException {
            List<Material> result = new ArrayList<>();
            for (JsonElement element : array(root, "materials")) {
                JsonObject material = element.getAsJsonObject();
                JsonObject pbr = object(material, "pbrMetallicRoughness");
                float[] color = floats(pbr.getAsJsonArray("baseColorFactor"), new float[]{1,1,1,1});
                if (color.length != 4) throw new IOException("baseColorFactor must have four values");
                int texture = -1;
                if (pbr.has("baseColorTexture"))
                    texture = integer(pbr.getAsJsonObject("baseColorTexture"), "index", -1);
                result.add(new Material(color, number(pbr, "metallicFactor", 1),
                        number(pbr, "roughnessFactor", 1), texture));
            }
            return result;
        }

        private List<Mesh> decodeMeshes(int materialCount) throws IOException {
            List<Mesh> result = new ArrayList<>();
            for (JsonElement meshElement : array(root, "meshes")) {
                JsonObject mesh = meshElement.getAsJsonObject();
                List<Primitive> primitives = new ArrayList<>();
                for (JsonElement primitiveElement : array(mesh, "primitives")) {
                    JsonObject primitive = primitiveElement.getAsJsonObject();
                    if (integer(primitive, "mode", 4) != 4) continue;
                    JsonObject attributes = object(primitive, "attributes");
                    if (!attributes.has("POSITION")) throw new IOException("Mesh primitive has no POSITION attribute");
                    float[] positions = readFloats(index(attributes, "POSITION"), 3);
                    int count = positions.length / 3;
                    float[] normals = attributes.has("NORMAL") ? readFloats(index(attributes, "NORMAL"), 3) : new float[0];
                    float[] uv = attributes.has("TEXCOORD_0") ? readFloats(index(attributes, "TEXCOORD_0"), 2) : new float[0];
                    int[] joints = attributes.has("JOINTS_0") ? readJointIndices(index(attributes, "JOINTS_0")) : new int[0];
                    float[] weights = attributes.has("WEIGHTS_0") ? readFloats(index(attributes, "WEIGHTS_0"), 4) : new float[0];
                    int[] joints1 = attributes.has("JOINTS_1") ? readJointIndices(index(attributes, "JOINTS_1")) : new int[0];
                    float[] weights1 = attributes.has("WEIGHTS_1") ? readFloats(index(attributes, "WEIGHTS_1"), 4) : new float[0];
                    if (normals.length != 0 && normals.length != count * 3) throw new IOException("NORMAL count differs from POSITION");
                    if (uv.length != 0 && uv.length != count * 2) throw new IOException("TEXCOORD_0 count differs from POSITION");
                    if (joints.length != 0 && joints.length != count * 4) throw new IOException("JOINTS_0 count differs from POSITION");
                    if (joints1.length != 0 && joints1.length != count * 4) throw new IOException("JOINTS_1 count differs from POSITION");
                    if (weights.length != 0 && weights.length != count * 4) throw new IOException("WEIGHTS_0 count differs from POSITION");
                    if (weights1.length != 0 && weights1.length != count * 4) throw new IOException("WEIGHTS_1 count differs from POSITION");
                    if ((joints.length == 0) != (weights.length == 0))
                        throw new IOException("JOINTS_0 and WEIGHTS_0 must be provided together");
                    if ((joints1.length == 0) != (weights1.length == 0))
                        throw new IOException("JOINTS_1 and WEIGHTS_1 must be provided together");
                    if (joints1.length != 0 && joints.length == 0)
                        throw new IOException("JOINTS_1 requires JOINTS_0");
                    if (weights.length != 0) {
                        for (int vertex = 0; vertex < count; vertex++) {
                            int base = vertex * 4;
                            float sum = 0.0F;
                            for (int influence = 0; influence < 4; influence++) {
                                float weight = weights[base + influence];
                                if (!Float.isFinite(weight) || weight < 0.0F)
                                    throw new IOException("Skin weights must be finite and non-negative");
                                sum += weight;
                            }
                            if (weights1.length != 0) for (int influence = 0; influence < 4; influence++) {
                                float weight = weights1[base + influence];
                                if (!Float.isFinite(weight) || weight < 0.0F)
                                    throw new IOException("Secondary skin weights must be finite and non-negative");
                                sum += weight;
                            }
                            if (!Float.isFinite(sum) || sum <= 1.0e-8F)
                                throw new IOException("Skinned vertex has no positive joint influence");
                            for (int influence = 0; influence < 4; influence++) weights[base + influence] /= sum;
                            if (weights1.length != 0) for (int influence = 0; influence < 4; influence++) weights1[base + influence] /= sum;
                        }
                    }
                    int[] indices = primitive.has("indices")
                            ? readInts(index(primitive, "indices"), 1) : sequential(count);
                    if (indices.length % 3 != 0) throw new IOException("TRIANGLES index count is not divisible by three");
                    for (int value : indices) if (value < 0 || value >= count) throw new IOException("Mesh index is out of range");
                    List<MorphTarget> morphTargets = decodeMorphTargets(primitive, count, normals.length != 0);
                    int material = integer(primitive, "material", -1);
                    if (material >= materialCount) throw new IOException("Primitive material index is out of range");
                    vertices += count;
                    triangles += indices.length / 3;
                    primitives.add(new Primitive(positions, normals, uv, indices, joints, weights, joints1, weights1, morphTargets, material));
                }
                int targetCount = primitives.isEmpty() ? 0 : primitives.get(0).morphTargets().size();
                for (Primitive primitive : primitives)
                    if (primitive.morphTargets().size() != targetCount)
                        throw new IOException("All primitives in a mesh must expose the same morph target count");
                float[] meshWeights = floats(mesh.getAsJsonArray("weights"), new float[targetCount]);
                if (meshWeights.length != 0 && meshWeights.length != targetCount)
                    throw new IOException("Mesh morph weight count differs from target count");
                validateMorphWeights(meshWeights, "Mesh morph weights");
                result.add(new Mesh(string(mesh, "name", "mesh_" + result.size()), List.copyOf(primitives), meshWeights));
            }
            return result;
        }

        private List<MorphTarget> decodeMorphTargets(JsonObject primitive, int vertexCount,
                                                          boolean hasNormals) throws IOException {
            List<MorphTarget> targets = new ArrayList<>();
            JsonArray source = array(primitive, "targets");
            if (source.size() > 64) throw new IOException("Primitive morph target count exceeds safety limit");
            for (JsonElement element : source) {
                JsonObject target = element.getAsJsonObject();
                float[] positions = target.has("POSITION") ? readFloats(index(target, "POSITION"), 3) : new float[0];
                float[] normals = target.has("NORMAL") ? readFloats(index(target, "NORMAL"), 3) : new float[0];
                if (positions.length != 0 && positions.length != vertexCount * 3)
                    throw new IOException("Morph POSITION count differs from base mesh");
                if (normals.length != 0 && normals.length != vertexCount * 3)
                    throw new IOException("Morph NORMAL count differs from base mesh");
                if (normals.length != 0 && !hasNormals)
                    throw new IOException("Morph NORMAL requires base NORMAL attributes");
                for (float value : positions) if (!Float.isFinite(value))
                    throw new IOException("Morph POSITION contains a non-finite delta");
                for (float value : normals) if (!Float.isFinite(value))
                    throw new IOException("Morph NORMAL contains a non-finite delta");
                targets.add(new MorphTarget(positions, normals));
            }
            return List.copyOf(targets);
        }

        private List<Node> decodeNodes() throws IOException {
            List<Node> result = new ArrayList<>();
            for (JsonElement element : array(root, "nodes")) {
                JsonObject node = element.getAsJsonObject();
                result.add(new Node(string(node, "name", "node_" + result.size()),
                        integer(node, "mesh", -1), integer(node, "skin", -1),
                        ints(node.getAsJsonArray("children")),
                        floats(node.getAsJsonArray("translation"), new float[]{0,0,0}),
                        floats(node.getAsJsonArray("rotation"), new float[]{0,0,0,1}),
                        floats(node.getAsJsonArray("scale"), new float[]{1,1,1}),
                        floats(node.getAsJsonArray("matrix"), new float[0]),
                        floats(node.getAsJsonArray("weights"), new float[0])));
            }
            return result;
        }

        private static void validateMorphWeights(float[] weights, String label) throws IOException {
            for (float weight : weights)
                if (!Float.isFinite(weight)) throw new IOException(label + " contain a non-finite value");
        }

        private List<Skin> decodeSkins() throws IOException {
            List<Skin> result = new ArrayList<>();
            for (JsonElement element : array(root, "skins")) {
                JsonObject skin = element.getAsJsonObject();
                int[] joints = ints(skin.getAsJsonArray("joints"));
                if (joints.length == 0) throw new IOException("Skin must contain at least one joint");
                int nodeCount = array(root, "nodes").size();
                for (int joint : joints)
                    if (joint < 0 || joint >= nodeCount)
                        throw new IOException("Skin joint node index is out of range");
                int skeleton = integer(skin, "skeleton", -1);
                if (skeleton >= nodeCount || skeleton < -1)
                    throw new IOException("Skin skeleton node index is out of range");
                float[] matrices = skin.has("inverseBindMatrices")
                        ? readFloats(integer(skin, "inverseBindMatrices", -1), 16) : new float[0];
                if (matrices.length != 0 && matrices.length != joints.length * 16)
                    throw new IOException("inverseBindMatrices count differs from skin joints");
                result.add(new Skin(string(skin, "name", "skin_" + result.size()), joints,
                        matrices, skeleton));
            }
            return result;
        }

        private void validateScene(List<Mesh> meshes, List<Node> nodes, List<Skin> skins) throws IOException {
            for (int nodeIndex = 0; nodeIndex < nodes.size(); nodeIndex++) {
                Node node = nodes.get(nodeIndex);
                if (node.mesh() < -1 || node.mesh() >= meshes.size())
                    throw new IOException("Node mesh index is out of range");
                if (node.skin() < -1 || node.skin() >= skins.size())
                    throw new IOException("Node skin index is out of range");
                for (int child : node.children())
                    if (child < 0 || child >= nodes.size() || child == nodeIndex)
                        throw new IOException("Node child index is invalid");
                if (node.skin() >= 0 && node.mesh() < 0)
                    throw new IOException("Node references a skin without a mesh");
                if (node.mesh() >= 0) {
                    Mesh mesh = meshes.get(node.mesh());
                    int targetCount = mesh.weights().length;
                    if (node.weights().length != 0 && node.weights().length != targetCount)
                        throw new IOException("Node morph weight count differs from mesh target count");
                    validateMorphWeights(node.weights(), "Node morph weights");
                }
                if (node.skin() >= 0) {
                    Skin skin = skins.get(node.skin());
                    for (Primitive primitive : meshes.get(node.mesh()).primitives()) {
                        int[] joints = primitive.joints();
                        int[] joints1 = primitive.joints1();
                        for (int joint : joints) if (joint < 0 || joint >= skin.joints().length)
                            throw new IOException("Vertex JOINTS_0 index exceeds the node skin joint count");
                        for (int joint : joints1) if (joint < 0 || joint >= skin.joints().length)
                            throw new IOException("Vertex JOINTS_1 index exceeds the node skin joint count");
                    }
                }
                for (float value : node.translation()) if (!Float.isFinite(value))
                    throw new IOException("Node translation contains a non-finite value");
                for (float value : node.rotation()) if (!Float.isFinite(value))
                    throw new IOException("Node rotation contains a non-finite value");
                for (float value : node.scale()) if (!Float.isFinite(value))
                    throw new IOException("Node scale contains a non-finite value");
                for (float value : node.matrix()) if (!Float.isFinite(value))
                    throw new IOException("Node matrix contains a non-finite value");
            }
            for (Skin skin : skins)
                for (float value : skin.inverseBindMatrices()) if (!Float.isFinite(value))
                    throw new IOException("Inverse bind matrix contains a non-finite value");
        }

        private List<Animation> decodeAnimations(List<Mesh> meshes) throws IOException {
            List<Animation> result = new ArrayList<>();
            for (JsonElement element : array(root, "animations")) {
                JsonObject animation = element.getAsJsonObject();
                java.util.Set<Integer> morphSamplerIndices = new java.util.HashSet<>();
                for (JsonElement channelElement : array(animation, "channels")) {
                    JsonObject channel = channelElement.getAsJsonObject();
                    if ("weights".equals(string(object(channel, "target"), "path", "")))
                        morphSamplerIndices.add(integer(channel, "sampler", -1));
                }
                List<AnimationSampler> samplers = new ArrayList<>();
                for (JsonElement samplerElement : array(animation, "samplers")) {
                    JsonObject sampler = samplerElement.getAsJsonObject();
                    int input = integer(sampler, "input", -1);
                    int output = integer(sampler, "output", -1);
                    float[] times = readFloats(input, 1);
                    int components = accessorComponents(output);
                    float[] values = readFloats(output, components);
                    if (times.length == 0 || values.length == 0) throw new IOException("Animation sampler is empty");
                    for (int key = 0; key < times.length; key++) {
                        if (!Float.isFinite(times[key]) || times[key] < 0
                                || (key > 0 && times[key] <= times[key - 1]))
                            throw new IOException("Animation input times must be finite, non-negative and strictly increasing");
                    }
                    String interpolation = string(sampler, "interpolation", "LINEAR");
                    if (!"LINEAR".equals(interpolation) && !"STEP".equals(interpolation)
                            && !"CUBICSPLINE".equals(interpolation))
                        throw new IOException("Unsupported animation interpolation: " + interpolation);
                    int factor = "CUBICSPLINE".equals(interpolation) ? 3 : 1;
                    if (!morphSamplerIndices.contains(samplers.size())
                            && (long) times.length * components * factor != values.length)
                        throw new IOException("Animation sampler input/output counts do not match");
                    for (float value : values) if (!Float.isFinite(value))
                        throw new IOException("Animation output contains a non-finite value");
                    samplers.add(new AnimationSampler(times, values, interpolation, components));
                }
                List<AnimationChannel> channels = new ArrayList<>();
                for (JsonElement channelElement : array(animation, "channels")) {
                    JsonObject channel = channelElement.getAsJsonObject();
                    JsonObject target = object(channel, "target");
                    int samplerIndex = integer(channel, "sampler", -1);
                    int nodeIndex = integer(target, "node", -1);
                    String path = string(target, "path", "");
                    if (samplerIndex < 0 || samplerIndex >= samplers.size())
                        throw new IOException("Animation channel sampler index is out of range");
                    if (nodeIndex < 0 || nodeIndex >= array(root, "nodes").size())
                        throw new IOException("Animation channel node index is out of range");
                    if (!"translation".equals(path) && !"rotation".equals(path)
                            && !"scale".equals(path) && !"weights".equals(path))
                        throw new IOException("Unsupported animation target path: " + path);
                    int expected = "rotation".equals(path) ? 4 : ("weights".equals(path) ? -1 : 3);
                    if (expected > 0 && samplers.get(samplerIndex).components() != expected)
                        throw new IOException("Animation channel output dimensions do not match target path");
                    if ("weights".equals(path)) {
                        JsonObject targetNode = array(root, "nodes").get(nodeIndex).getAsJsonObject();
                        int meshIndex = integer(targetNode, "mesh", -1);
                        if (meshIndex < 0 || meshIndex >= meshes.size())
                            throw new IOException("Morph animation target node has no valid mesh");
                        int targetCount = meshes.get(meshIndex).weights().length;
                        AnimationSampler sourceSampler = samplers.get(samplerIndex);
                        int factor = "CUBICSPLINE".equals(sourceSampler.interpolation()) ? 3 : 1;
                        if (targetCount <= 0 || (long) sourceSampler.times().length * targetCount * factor
                                != sourceSampler.values().length)
                            throw new IOException("Morph animation output count does not match target mesh weights");
                        samplers.set(samplerIndex, new AnimationSampler(sourceSampler.times(),
                                sourceSampler.values(), sourceSampler.interpolation(), targetCount));
                    }
                    channels.add(new AnimationChannel(samplerIndex, nodeIndex, path));
                }
                result.add(new Animation(string(animation, "name", "animation_" + result.size()),
                        List.copyOf(samplers), List.copyOf(channels)));
            }
            return result;
        }

        private int accessorComponents(int accessorIndex) throws IOException {
            JsonObject accessor = accessor(accessorIndex);
            return components(string(accessor, "type", ""));
        }

        private float[] readFloats(int accessorIndex, int expectedComponents) throws IOException {
            JsonObject accessor = accessor(accessorIndex);
            int componentType = integer(accessor, "componentType", -1);
            int components = components(string(accessor, "type", ""));
            if (components != expectedComponents) throw new IOException("Unexpected accessor component count");
            int count = integer(accessor, "count", -1);
            if (count < 0 || count > 4_000_000) throw new IOException("Accessor count outside safety limit");
            ByteBuffer data = accessorData(accessor, componentType, components, count);
            float[] result = new float[count * components];
            for (int i = 0; i < result.length; i++) result[i] = componentFloat(data, componentType, accessorBoolean(accessor, "normalized"));
            return result;
        }

        /** glTF JOINTS_n attributes are unsigned byte or unsigned short VEC4 values. */
        private int[] readJointIndices(int accessorIndex) throws IOException {
            JsonObject accessor = accessor(accessorIndex);
            int componentType = integer(accessor, "componentType", -1);
            if (componentType != 5121 && componentType != 5123)
                throw new IOException("JOINTS attributes must use UNSIGNED_BYTE or UNSIGNED_SHORT");
            if (accessorBoolean(accessor, "normalized"))
                throw new IOException("JOINTS attributes must not be normalized");
            return readInts(accessorIndex, 4);
        }

        private int[] readInts(int accessorIndex, int expectedComponents) throws IOException {
            JsonObject accessor = accessor(accessorIndex);
            int componentType = integer(accessor, "componentType", -1);
            int components = components(string(accessor, "type", ""));
            if (components != expectedComponents) throw new IOException("Unexpected integer accessor component count");
            if (componentType != 5121 && componentType != 5123 && componentType != 5125)
                throw new IOException("Integer accessor must use unsigned byte/short/int");
            int count = integer(accessor, "count", -1);
            if (count < 0 || count > 4_000_000) throw new IOException("Accessor count outside safety limit");
            ByteBuffer data = accessorData(accessor, componentType, components, count);
            int[] result = new int[count * components];
            for (int i = 0; i < result.length; i++) result[i] = componentInt(data, componentType);
            return result;
        }

        private ByteBuffer accessorData(JsonObject accessor, int componentType, int components, int count) throws IOException {
            int componentSize = componentBytes(componentType);
            long elementBytesLong = (long) componentSize * components;
            long totalBytes = elementBytesLong * count;
            if (elementBytesLong <= 0 || totalBytes > 64L * 1024 * 1024)
                throw new IOException("Accessor byte size exceeds safety limit");
            int elementBytes = (int) elementBytesLong;
            ByteBuffer compact = ByteBuffer.allocate((int) totalBytes).order(ByteOrder.LITTLE_ENDIAN);

            // A sparse-only accessor has an implicit all-zero base.
            if (accessor.has("bufferView")) {
                int viewIndex = integer(accessor, "bufferView", -1);
                int accessorOffset = integer(accessor, "byteOffset", 0);
                copyViewElements(viewIndex, accessorOffset, count, elementBytes, compact);
            } else if (accessor.has("byteOffset")) {
                throw new IOException("Accessor byteOffset is present without bufferView");
            }

            if (accessor.has("sparse")) {
                JsonObject sparse = accessor.getAsJsonObject("sparse");
                int sparseCount = integer(sparse, "count", -1);
                if (sparseCount < 0 || sparseCount > count)
                    throw new IOException("Sparse accessor count is outside accessor bounds");
                JsonObject indices = object(sparse, "indices");
                int indexType = integer(indices, "componentType", -1);
                if (indexType != 5121 && indexType != 5123 && indexType != 5125)
                    throw new IOException("Sparse indices must use unsigned byte/short/int");
                int indexSize = componentBytes(indexType);
                int indexView = integer(indices, "bufferView", -1);
                int indexOffset = integer(indices, "byteOffset", 0);
                ByteBuffer sparseIndices = readTightView(indexView, indexOffset, sparseCount, indexSize);
                JsonObject values = object(sparse, "values");
                int valueView = integer(values, "bufferView", -1);
                int valueOffset = integer(values, "byteOffset", 0);
                ByteBuffer sparseValues = readTightView(valueView, valueOffset, sparseCount, elementBytes);

                int previous = -1;
                for (int i = 0; i < sparseCount; i++) {
                    int target = componentInt(sparseIndices, indexType);
                    if (target <= previous || target >= count)
                        throw new IOException("Sparse indices must be strictly increasing and in range");
                    previous = target;
                    ByteBuffer row = sparseValues.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    row.position(i * elementBytes);
                    row.limit((i + 1) * elementBytes);
                    ByteBuffer destination = compact.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    destination.position(target * elementBytes);
                    destination.put(row);
                }
            }
            compact.position(0);
            return compact;
        }

        private void copyViewElements(int viewIndex, int accessorOffset, int count,
                                      int elementBytes, ByteBuffer destination) throws IOException {
            if (viewIndex < 0 || viewIndex >= views.size())
                throw new IOException("Accessor bufferView is missing/out of range");
            JsonObject view = views.get(viewIndex).getAsJsonObject();
            if (integer(view, "buffer", 0) != 0)
                throw new IOException("Only embedded buffer 0 is supported");
            int stride = integer(view, "byteStride", elementBytes);
            if (stride < elementBytes || stride > 252)
                throw new IOException("Invalid accessor byteStride");
            int viewOffset = integer(view, "byteOffset", 0);
            int viewLength = integer(view, "byteLength", -1);
            long lastEnd = (long) viewOffset + accessorOffset
                    + (long) Math.max(0, count - 1) * stride + elementBytes;
            if (viewOffset < 0 || accessorOffset < 0 || viewLength < 0
                    || lastEnd > (long) viewOffset + viewLength || lastEnd > bin.capacity())
                throw new IOException("Accessor reads outside its bufferView/BIN chunk");
            for (int i = 0; i < count; i++) {
                int start = viewOffset + accessorOffset + i * stride;
                ByteBuffer row = bin.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                row.position(start);
                row.limit(start + elementBytes);
                destination.put(row);
            }
        }

        private ByteBuffer readTightView(int viewIndex, int offset, int count, int elementBytes) throws IOException {
            if (viewIndex < 0 || viewIndex >= views.size())
                throw new IOException("Sparse bufferView is missing/out of range");
            JsonObject view = views.get(viewIndex).getAsJsonObject();
            if (integer(view, "buffer", 0) != 0)
                throw new IOException("Only embedded buffer 0 is supported");
            int viewOffset = integer(view, "byteOffset", 0);
            int viewLength = integer(view, "byteLength", -1);
            long end = (long) viewOffset + offset + (long) count * elementBytes;
            if (offset < 0 || viewOffset < 0 || viewLength < 0
                    || end > (long) viewOffset + viewLength || end > bin.capacity())
                throw new IOException("Sparse data reads outside its bufferView/BIN chunk");
            ByteBuffer result = bin.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            result.position(viewOffset + offset);
            result.limit((int) end);
            return result.slice().order(ByteOrder.LITTLE_ENDIAN);
        }

        private JsonObject accessor(int index) throws IOException {
            if (index < 0 || index >= accessors.size()) throw new IOException("Accessor index out of range: " + index);
            return accessors.get(index).getAsJsonObject();
        }
    }

    private static int componentBytes(int type) throws IOException {
        return switch (type) {
            case 5120, 5121 -> 1;
            case 5122, 5123 -> 2;
            case 5125, 5126 -> 4;
            default -> throw new IOException("Unsupported glTF componentType: " + type);
        };
    }

    private static float componentFloat(ByteBuffer data, int type, boolean normalized) throws IOException {
        return switch (type) {
            case 5126 -> data.getFloat();
            case 5120 -> { byte v = data.get(); yield normalized ? Math.max(v / 127.0F, -1.0F) : v; }
            case 5121 -> { int v = Byte.toUnsignedInt(data.get()); yield normalized ? v / 255.0F : v; }
            case 5122 -> { short v = data.getShort(); yield normalized ? Math.max(v / 32767.0F, -1.0F) : v; }
            case 5123 -> { int v = Short.toUnsignedInt(data.getShort()); yield normalized ? v / 65535.0F : v; }
            case 5125 -> { long v = Integer.toUnsignedLong(data.getInt()); yield normalized ? (float)(v / 4294967295.0) : (float)v; }
            default -> throw new IOException("Unsupported float conversion componentType: " + type);
        };
    }

    private static int componentInt(ByteBuffer data, int type) {
        return switch (type) {
            case 5121 -> Byte.toUnsignedInt(data.get());
            case 5123 -> Short.toUnsignedInt(data.getShort());
            case 5125 -> data.getInt();
            default -> throw new IllegalArgumentException("Not an unsigned integer component type");
        };
    }

    private static int components(String type) throws IOException {
        return switch (type) {
            case "SCALAR" -> 1;
            case "VEC2" -> 2;
            case "VEC3" -> 3;
            case "VEC4", "MAT2" -> 4;
            case "MAT3" -> 9;
            case "MAT4" -> 16;
            default -> throw new IOException("Unsupported glTF accessor type: " + type);
        };
    }

    private static int index(JsonObject object, String key) throws IOException {
        int value = integer(object, key, -1);
        if (value < 0) throw new IOException("Missing accessor index: " + key);
        return value;
    }

    private static int[] sequential(int count) {
        int[] result = new int[count];
        for (int i = 0; i < count; i++) result[i] = i;
        return result;
    }

    private static int[] ints(JsonArray array) {
        if (array == null) return new int[0];
        int[] result = new int[array.size()];
        for (int i = 0; i < result.length; i++) result[i] = array.get(i).getAsInt();
        return result;
    }

    private static float[] floats(JsonArray array, float[] fallback) {
        if (array == null) return fallback.clone();
        float[] result = new float[array.size()];
        for (int i = 0; i < result.length; i++) result[i] = array.get(i).getAsFloat();
        return result;
    }

    private static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static JsonObject object(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    private static String string(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : fallback;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback;
    }

    private static float number(JsonObject object, String key, float fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsFloat() : fallback;
    }

    private static boolean accessorBoolean(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsBoolean();
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read == 0) continue;
            if (output.size() + read > 128 * 1024 * 1024)
                throw new IOException("GLB exceeds the 128 MiB safety limit");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
