package dev.worldforge.people.mc.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class GlbModelLoaderTest {
    @Test
    void decodesSparseOnlyPositionAccessor() throws Exception {
        byte[] glb = sparsePositionFixture(false);
        GlbModelLoader.Model model = GlbModelLoader.decode(glb);
        float[] positions = model.meshes().get(0).primitives().get(0).positions();
        assertArrayEquals(new float[]{0,0,0, 1,0,0, 0,1,0}, positions, 0.00001F);
    }

    @Test
    void rejectsSparseIndicesOutsideAccessor() {
        assertThrows(IOException.class, () -> GlbModelLoader.decode(sparsePositionFixture(true)));
    }

    private static byte[] sparsePositionFixture(boolean invalidIndex) throws Exception {
        JsonObject root = new JsonObject();
        JsonObject asset = new JsonObject(); asset.addProperty("version", "2.0"); root.add("asset", asset);
        JsonArray buffers = new JsonArray(); JsonObject buffer = new JsonObject();
        buffer.addProperty("byteLength", 40); buffers.add(buffer); root.add("buffers", buffers);
        JsonArray views = new JsonArray();
        JsonObject indexView = new JsonObject(); indexView.addProperty("buffer", 0);
        indexView.addProperty("byteOffset", 0); indexView.addProperty("byteLength", 3); views.add(indexView);
        JsonObject valueView = new JsonObject(); valueView.addProperty("buffer", 0);
        valueView.addProperty("byteOffset", 4); valueView.addProperty("byteLength", 36); views.add(valueView);
        root.add("bufferViews", views);
        JsonArray accessors = new JsonArray(); JsonObject accessor = new JsonObject();
        accessor.addProperty("componentType", 5126); accessor.addProperty("count", 3); accessor.addProperty("type", "VEC3");
        JsonObject sparse = new JsonObject(); sparse.addProperty("count", 3);
        JsonObject indices = new JsonObject(); indices.addProperty("bufferView", 0); indices.addProperty("componentType", 5121);
        sparse.add("indices", indices);
        JsonObject values = new JsonObject(); values.addProperty("bufferView", 1); sparse.add("values", values);
        accessor.add("sparse", sparse); accessors.add(accessor); root.add("accessors", accessors);
        JsonObject attributes = new JsonObject(); attributes.addProperty("POSITION", 0);
        JsonObject primitive = new JsonObject(); primitive.add("attributes", attributes);
        JsonArray primitives = new JsonArray(); primitives.add(primitive);
        JsonObject mesh = new JsonObject(); mesh.add("primitives", primitives);
        JsonArray meshes = new JsonArray(); meshes.add(mesh); root.add("meshes", meshes);

        ByteBuffer binary = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        binary.put((byte) 0).put((byte) 1).put((byte) (invalidIndex ? 3 : 2)).put((byte) 0);
        binary.putFloat(0).putFloat(0).putFloat(0);
        binary.putFloat(1).putFloat(0).putFloat(0);
        binary.putFloat(0).putFloat(1).putFloat(0);
        byte[] json = root.toString().getBytes(StandardCharsets.UTF_8);
        int jsonLength = (json.length + 3) & ~3;
        int total = 12 + 8 + jsonLength + 8 + binary.capacity();
        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546C67).putInt(2).putInt(total);
        out.putInt(jsonLength).putInt(0x4E4F534A).put(json);
        while (out.position() < 20 + jsonLength) out.put((byte) 0x20);
        out.putInt(binary.capacity()).putInt(0x004E4942).put(binary.array());
        return out.array();
    }
}
