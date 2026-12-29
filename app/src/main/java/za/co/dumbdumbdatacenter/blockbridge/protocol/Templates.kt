package za.co.dumbdumbdatacenter.blockbridge.protocol

/*
 * Server packet payloads (without the packet header) that a console needs to see before it will
 * act on a Transfer packet. Recorded from a working Minecraft Bedrock 26.60 session (protocol 2225)
 * by FlowLabsWorks/NetherNetProxy, MIT License, Copyright (c) 2026 FlowLabsWorks.
 * Source: https://github.com/FlowLabsWorks/NetherNetProxy (tools/protocolwatch/templates.json).
 * See THIRD_PARTY_NOTICES.md.
 *
 * When Mojang changes one of these packets the console stops after StartGame (11) or
 * ResourcePackStack (7) and never sends SetLocalPlayerAsInitialised. Re-record them as described
 * in NetherNetProxy's docs/UPDATING.md and replace the hex below.
 */
object Templates {
    /** The game version the templates were recorded against. */
    const val RECORDED_PROTOCOL = 2225
    const val RECORDED_VERSION = "1.26.60"

    /**
     * 1.26.70: NetworkSettings gains a trailing SCTP recovery profile byte and Transfer an optional
     * UI-options struct (Mojang/bedrock-protocol-docs v1.26.70, CloudburstMC/Protocol v2259). The
     * other templated packets keep their 2225 wire layout.
     */
    const val PROTOCOL_26_70 = 2259

    /** Threshold 256, flate, no client throttling. */
    val NETWORK_SETTINGS: ByteArray = Hex.decode("00010000000000000000")

    /** [NETWORK_SETTINGS] in the console's layout: 2259+ adds SCTP recovery profile 0 (Default). */
    fun networkSettings(protocol: Int): ByteArray =
        if (protocol >= PROTOCOL_26_70) NETWORK_SETTINGS + byteArrayOf(0) else NETWORK_SETTINGS
    /** PlayStatus LoginSuccess. */
    val PLAY_STATUS_LOGIN_SUCCESS: ByteArray = Hex.decode("00000000")
    /** PlayStatus PlayerSpawn. */
    val PLAY_STATUS_SPAWN: ByteArray = Hex.decode("00000003")
    /** No packs, nothing forced. */
    val RESOURCE_PACKS_INFO: ByteArray = Hex.decode("00000000000000000000000000000000000000000000")
    val RESOURCE_PACK_STACK: ByteArray = Hex.decode(
        "00082464333463666134622d326164312d343533642d613064622d36363862343239613365613007312e32362e343000" +
        "2462343163323738352d633531322d346134392d616635362d33613837616664343763353707312e32312e3330002461" +
        "346466306362332d313762652d343136332d383864372d66636637303032623933356407312e32312e32300024643139" +
        "61646666652d613265312d346230322d383433362d63613435383333363863383907312e32312e313000243835643536" +
        "3033642d323832342d346232312d383034342d33346634343166346663653106312e32312e3000246539373763643133" +
        "2d306131312d343631382d393666622d30336466653963343336303807312e32302e3630002430363734373231632d61" +
        "3061612d343161312d396261382d31656433336561336537656407312e32302e3530002430666261343036332d646261" +
        "312d343238312d396238392d66663933393036353335333005312e302e300007312e32362e3630010000000763616d65" +
        "726173010000"
    )
    /** Packet 313. */
    val JIGSAW_STRUCTURE_DATA: ByteArray = Hex.decode("0a00090a70726f636573736f72730a00090e74656d706c6174655f706f6f6c730a0009076a6967736177730a00090e7374727563747572655f736574730a0000")
    /** Packet 337. */
    val VOXEL_SHAPES: ByteArray = Hex.decode("00000000")
    /** The recorded world name "survival" is swapped for "transfer" in code: same length, same layout. */
    val START_GAME: ByteArray = Hex.decode(
        "000000000000000000000000000000000000000000000000000000000000000000000002000000000000010000000000" +
        "000100000000000000000000010100000100000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000008737572766976616c00000000000000000000000000002430353632666435302d36396465" +
        "2d346230302d623632612d3666323861353063366138320007312e32362e36300a000000000000000000000000000000" +
        "00000000000000000000000000000000000000"
    ).let { replaceOnce(it, "survival".toByteArray(), "transfer".toByteArray()) }
    val ITEM_REGISTRY: ByteArray = Hex.decode("00")
    /** ChunkRadiusUpdated: radius 16 (zig-zag varint 0x20). */
    val CHUNK_RADIUS_UPDATED: ByteArray = Hex.decode("20")
    /** Packet 145. */
    val CREATIVE_CONTENT: ByteArray = Hex.decode("0000")

    internal fun replaceOnce(data: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        require(from.size == to.size) { "replacement must keep the layout" }
        for (i in 0..data.size - from.size) {
            if ((from.indices).all { data[i + it] == from[it] }) {
                return data.copyOf().also { to.copyInto(it, i) }
            }
        }
        error("template does not contain the recorded world name")
    }
}
