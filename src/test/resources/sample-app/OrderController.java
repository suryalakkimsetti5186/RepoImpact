public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    public void checkout() {
        this.orderService.placeOrder();
    }
}
