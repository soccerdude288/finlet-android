package app.finlet.android.data

interface SecureStore {
    fun token(serverId: String, userId: String): String?
    fun setToken(token: String, serverId: String, userId: String)
    fun deleteToken(serverId: String, userId: String)
    fun deleteTokens(serverId: String)
    fun blob(key: String): String?
    fun setBlob(key: String, value: String)
    fun removeBlob(key: String)
}
