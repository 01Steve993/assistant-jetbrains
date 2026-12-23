package app

import data.UserRepository

class ProfileViewModel(private val repo: UserRepository) {
    fun profile(id: Long) = repo.<caret>
}
