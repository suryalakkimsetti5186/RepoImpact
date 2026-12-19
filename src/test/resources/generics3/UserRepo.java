public class UserRepo extends BaseRepo<User> {
    public User find(Long id) {
        return new User();
    }
}
