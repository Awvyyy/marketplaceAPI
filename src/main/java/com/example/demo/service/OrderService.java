package com.example.demo.service;

import com.example.demo.exceptions.BadRequestException;
import com.example.demo.exceptions.ConflictException;
import com.example.demo.exceptions.NotFoundException;
import com.example.demo.mapper.OrderMapper;
import com.example.demo.mapper.ProductMapper;
import com.example.demo.mapper.UserMapper;
import com.example.demo.model.Order;
import com.example.demo.model.Product;
import com.example.demo.model.User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class OrderService {

    private final OrderMapper orderMapper;
    private final ProductMapper productMapper;
    private final UserMapper userMapper;

    public OrderService(OrderMapper orderMapper, ProductMapper productMapper, UserMapper userMapper) {
        this.orderMapper = orderMapper;
        this.productMapper = productMapper;
        this.userMapper = userMapper;
    }

    public List<Order> getOrdersByBuyerId(Long buyerId){
        if (buyerId == null){
            throw new NotFoundException("User not found");
        }

        return orderMapper.findOrdersByBuyerId(buyerId);
    }

    @Transactional
    public Order createOrder(Long buyerId, Long productId, String destination, int amount) {
        if (buyerId == null) {
            throw new BadRequestException("buyerId cannot be null");
        }

        if (productId == null) {
            throw new BadRequestException("productId cannot be null");
        }

        if (destination == null || destination.isBlank()) {
            throw new BadRequestException("Destination cannot be null or empty");
        }

        if (amount <= 0) {
            throw new BadRequestException("Amount must be greater than 0");
        }

        // Lock the account before the product. Hold both locks through the order insert.
        User buyer = userMapper.lockById(buyerId);
        if (buyer == null) {
            throw new NotFoundException("Buyer not found");
        }

        Product product = productMapper.lockById(productId);
        if (product == null) {
            throw new NotFoundException("Product not found");
        }

        if (buyer.getId().equals(product.getSellerId())) {
            throw new ConflictException("Cannot buy your own product");
        }

        if (product.getStock() < amount) {
            throw new ConflictException("Not enough product stock");
        }

        BigDecimal totalPrice = product.getPrice().multiply(BigDecimal.valueOf(amount));

        if (buyer.getBalance().compareTo(totalPrice) < 0) {
            throw new ConflictException("Insufficient funds");
        }

        BigDecimal newBuyerBalance = buyer.getBalance().subtract(totalPrice);
        int updatedBuyerRows = userMapper.updateBalance(buyerId, newBuyerBalance);
        if (updatedBuyerRows != 1) {
            throw new ConflictException("Failed to update buyer balance");
        }

        int newStock = product.getStock() - amount;
        int updatedStockRows = productMapper.updateStock(productId, newStock);
        if (updatedStockRows != 1) {
            throw new ConflictException("Failed to update product stock");
        }

        Order order = new Order();
        order.setBuyerId(buyerId);
        order.setSellerId(product.getSellerId());
        order.setProductId(productId);
        order.setOrderPrice(totalPrice);
        order.setDestination(destination);
        order.setAmount(amount);

        int insertedRows = orderMapper.createOrder(order);
        if (insertedRows != 1) {
            throw new ConflictException("Failed to create order");
        }

        return orderMapper.findById(order.getId());
    }

    public Order getOrderById(Long id) {
        if (id == null) {
            throw new BadRequestException("Order id cannot be null");
        }

        Order order = orderMapper.findById(id);
        if (order == null) {
            throw new NotFoundException("Order not found");
        }

        return order;
    }

    @Transactional
    public Order updateStatus(Long id, String newStatus) {
        if (id == null) {
            throw new BadRequestException("Order id cannot be null");
        }

        if (newStatus == null || newStatus.isBlank()) {
            throw new BadRequestException("Status cannot be null or empty");
        }

        Order order = orderMapper.lockById(id);
        if (order == null) {
            throw new NotFoundException("Order not found");
        }

        String currentStatus = order.getStatus();

        boolean validTransition =
                ("ORDERED".equals(currentStatus) && "SHIPPED".equals(newStatus)) ||
                        ("SHIPPED".equals(currentStatus) && "READY_TO_CLAIM".equals(newStatus)) ||
                        ("READY_TO_CLAIM".equals(currentStatus) && "COMPLETED".equals(newStatus));

        if (!validTransition) {
            throw new BadRequestException("Invalid status transition");
        }

        int updatedRows = orderMapper.updateStatus(id, newStatus);
        if (updatedRows != 1) {
            throw new ConflictException("Failed to update order status");
        }

        if ("COMPLETED".equals(newStatus)) {
            User seller = userMapper.lockById(order.getSellerId());
            if (seller == null) {
                throw new NotFoundException("Seller not found");
            }

            BigDecimal newSellerBalance = seller.getBalance().add(order.getOrderPrice());
            int updatedSellerRows = userMapper.updateBalance(seller.getId(), newSellerBalance);
            if (updatedSellerRows != 1) {
                throw new ConflictException("Failed to update seller balance");
            }

            int newSellerSales = seller.getSales() + 1;
            int updatedSellerSalesRows = userMapper.updateSales(seller.getId(), newSellerSales);
            if (updatedSellerSalesRows != 1) {
                throw new ConflictException("Failed to update seller sales");
            }

            Product product = productMapper.lockById(order.getProductId());
            if (product == null) {
                throw new NotFoundException("Product not found");
            }

            if (product.getCreationFee() != null
                    && product.getCreationFee().compareTo(BigDecimal.ZERO) > 0
                    && !product.isCreationFeeRefunded()) {

                BigDecimal refundedSellerBalance = newSellerBalance.add(product.getCreationFee());

                int refundedBalanceRows = userMapper.updateBalance(seller.getId(), refundedSellerBalance);
                if (refundedBalanceRows != 1) {
                    throw new ConflictException("Failed to refund product creation fee");
                }

                int refundedFeeRows = productMapper.markCreationFeeRefunded(product.getId());
                if (refundedFeeRows != 1) {
                    throw new ConflictException("Failed to mark creation fee as refunded");
                }
            }
        }

        return orderMapper.findById(id);
    }

    public List<Order> getAllOrders (){
        return  orderMapper.findAll();
    }


}
