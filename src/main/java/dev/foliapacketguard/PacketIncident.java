package dev.foliapacketguard;

record PacketIncident(long timestampMillis, String playerName, String uuid, String ip, String reason) {
}
