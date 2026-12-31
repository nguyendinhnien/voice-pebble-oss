package vn.voicepebble.bench.core

/** Durable segments, called on the disk executor. Each call is one transaction and either holds or throws. */
interface Vault {
    fun save(owner: String, lines: List<Line>)
    fun load(owner: String): List<Line>
    fun drop(owner: String)
}
