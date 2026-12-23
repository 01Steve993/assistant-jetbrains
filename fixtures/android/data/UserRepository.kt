package data

interface UserRepository {
    fun loadUser(id: Long, source: String): String
}
