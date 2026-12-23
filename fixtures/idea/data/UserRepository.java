package data;

public interface UserRepository {
    String loadUser(long id, String source);
    String loadUser(String email);
}
