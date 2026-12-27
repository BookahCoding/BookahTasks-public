package dev.bookah.tasks.data

/** Where secrets are kept: the Android Keystore on the phone, Windows' own data protection on the PC. A value that cannot be read is null. */
interface Vault {
    suspend fun get(name: String): String?
    suspend fun put(name: String, value: String)
    suspend fun remove(name: String)
}

/** The signed-in Nextcloud account: three small values in the vault. */
class VaultSessionStore(private val vault: Vault) : SessionStore {
    override suspend fun load(): Session? {
        val server = vault.get("server") ?: return null
        val user = vault.get("user") ?: return null
        val pw = vault.get("secret") ?: return null
        return Session(server, user, pw)
    }

    override suspend fun save(session: Session) {
        vault.put("server", session.server); vault.put("user", session.user); vault.put("secret", session.appPassword)
    }

    override suspend fun clear() {
        vault.remove("server"); vault.remove("user"); vault.remove("secret")
    }
}
