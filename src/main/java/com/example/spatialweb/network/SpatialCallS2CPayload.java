package com.example.spatialweb.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public record SpatialCallS2CPayload(
    boolean featureEnabled,
    boolean serverVoicechatAvailable,
    List<CallScreenEntry> screens,
    List<PendingCallRequest> pendingRequests
) implements CustomPacketPayload {

    public record CallScreenEntry(
        UUID screenId,
        String ownerName,
        String dimension,
        double x,
        double y,
        double z,
        boolean isLocked,
        UUID activeCallId,
        boolean callCamEnabled,
        boolean callMicEnabled,
        UUID cameraHostUuid,
        byte camResOrdinal,
        byte camFpsOrdinal,
        boolean ownerCallsEnabled
    ) {
        public void write(RegistryFriendlyByteBuf buf) {
            buf.writeUUID(screenId);
            buf.writeUtf(ownerName != null ? ownerName : "Player");
            buf.writeUtf(dimension != null ? dimension : "minecraft:overworld");
            buf.writeDouble(x);
            buf.writeDouble(y);
            buf.writeDouble(z);
            buf.writeBoolean(isLocked);
            buf.writeBoolean(activeCallId != null);
            if (activeCallId != null) {
                buf.writeUUID(activeCallId);
            }
            buf.writeBoolean(callCamEnabled);
            buf.writeBoolean(callMicEnabled);
            buf.writeBoolean(cameraHostUuid != null);
            if (cameraHostUuid != null) {
                buf.writeUUID(cameraHostUuid);
            }
            buf.writeByte(camResOrdinal);
            buf.writeByte(camFpsOrdinal);
            buf.writeBoolean(ownerCallsEnabled);
        }

        public static CallScreenEntry read(RegistryFriendlyByteBuf buf) {
            return new CallScreenEntry(
                buf.readUUID(),
                buf.readUtf(),
                buf.readUtf(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readBoolean(),
                buf.readBoolean() ? buf.readUUID() : null,
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean() ? buf.readUUID() : null,
                buf.readByte(),
                buf.readByte(),
                buf.readBoolean()
            );
        }
    }

    public record PendingCallRequest(
        UUID callerScreenId,
        String callerOwnerName,
        UUID targetScreenId,
        String targetOwnerName,
        UUID existingCallId,
        long expiresAtMs
    ) {
        public void write(RegistryFriendlyByteBuf buf) {
            buf.writeUUID(callerScreenId);
            buf.writeUtf(callerOwnerName != null ? callerOwnerName : "Player");
            buf.writeUUID(targetScreenId);
            buf.writeUtf(targetOwnerName != null ? targetOwnerName : "Player");
            buf.writeBoolean(existingCallId != null);
            if (existingCallId != null) {
                buf.writeUUID(existingCallId);
            }
            buf.writeLong(expiresAtMs);
        }

        public static PendingCallRequest read(RegistryFriendlyByteBuf buf) {
            return new PendingCallRequest(
                buf.readUUID(),
                buf.readUtf(),
                buf.readUUID(),
                buf.readUtf(),
                buf.readBoolean() ? buf.readUUID() : null,
                buf.readLong()
            );
        }
    }

    public static final Type<SpatialCallS2CPayload> TYPE = new Type<>(
        Identifier.fromNamespaceAndPath("spatialweb", "s2c_call")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, SpatialCallS2CPayload> CODEC = CustomPacketPayload.codec(
        SpatialCallS2CPayload::write,
        SpatialCallS2CPayload::new
    );

    public SpatialCallS2CPayload(RegistryFriendlyByteBuf buf) {
        this(
            buf.readBoolean(),
            buf.readBoolean(),
            readEntries(buf),
            readRequests(buf)
        );
    }

    private static List<CallScreenEntry> readEntries(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<CallScreenEntry> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(CallScreenEntry.read(buf));
        }
        return list;
    }

    private static List<PendingCallRequest> readRequests(RegistryFriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<PendingCallRequest> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(PendingCallRequest.read(buf));
        }
        return list;
    }

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeBoolean(featureEnabled);
        buf.writeBoolean(serverVoicechatAvailable);
        if (screens != null) {
            buf.writeVarInt(screens.size());
            for (CallScreenEntry entry : screens) {
                entry.write(buf);
            }
        } else {
            buf.writeVarInt(0);
        }
        if (pendingRequests != null) {
            buf.writeVarInt(pendingRequests.size());
            for (PendingCallRequest req : pendingRequests) {
                req.write(buf);
            }
        } else {
            buf.writeVarInt(0);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
