class UserRepository:
    def load_user(self, user_id: int, *, source: str = "cache") -> str:
        return str(user_id)
