from data.users import UserRepository as Repo


def profile(uid: int):
    repo = Repo()
    return repo.<caret>
