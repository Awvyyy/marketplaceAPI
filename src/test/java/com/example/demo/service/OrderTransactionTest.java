package com.example.demo.service;

import com.example.demo.exceptions.BadRequestException;
import com.example.demo.exceptions.ConflictException;
import com.example.demo.model.Order;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
class OrderTransactionTest {
    @Autowired OrderService orders;
    @Autowired JdbcTemplate db;
    private long seller, first, second, item;

    private long user(String name, int funds) {
        return db.queryForObject("""
            INSERT INTO users(name, password_hash, country, balance)
            VALUES (?, 'unused', 'EE', ?) RETURNING id
            """, Long.class, name, funds);
    }

    @BeforeEach
    void seed() {
        seller = user("test_seller", 0);
        first = user("test_buyer_a", 10);
        second = user("test_buyer_b", 10);
        item = db.queryForObject("""
            INSERT INTO products(seller_id, title, description, price, stock, creation_fee)
            VALUES (?, 'Test item', 'Sample', 10, 1, 2) RETURNING id
            """, Long.class, seller);
    }

    @AfterEach
    void cleanUp() {
        db.update("DELETE FROM orders WHERE product_id = ?", item);
        db.update("DELETE FROM products WHERE id = ?", item);
        db.update("DELETE FROM users WHERE id IN (?,?,?)", seller, first, second);
    }

    // Each thread calls the proxied service in its own transaction.
    private void race(Supplier<Order> a, Supplier<Order> b, Class<? extends RuntimeException> rejection)
            throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            var left = pool.submit(() -> attempt(start, a, rejection));
            var right = pool.submit(() -> attempt(start, b, rejection));
            assertThat(left.get(15, TimeUnit.SECONDS) + right.get(15, TimeUnit.SECONDS)).isOne();
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private int attempt(CyclicBarrier start, Supplier<Order> operation,
                        Class<? extends RuntimeException> rejection) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            operation.get();
            return 1;
        } catch (RuntimeException error) {
            assertThat(error).isInstanceOf(rejection);
            return 0;
        }
    }

    private Order buy(long buyer) {
        return orders.createOrder(buyer, item, "EE", 1);
    }

    private void checkPurchase(int count, int stock, int balance) {
        assertThat(db.queryForObject("SELECT count(*) FROM orders WHERE product_id=?", Integer.class, item))
            .isEqualTo(count);
        assertThat(db.queryForObject("SELECT stock FROM products WHERE id=?", Integer.class, item))
            .isEqualTo(stock);
        assertThat(db.queryForObject("SELECT sum(balance) FROM users WHERE id IN (?,?)",
            Integer.class, first, second)).isEqualTo(balance);
    }

    @Test
    void onlyOneBuyerGetsTheLastUnit() throws Exception {
        race(() -> buy(first), () -> buy(second), ConflictException.class);
        checkPurchase(1, 0, 10);
    }

    @Test
    void concurrentOrdersCannotSpendTheSameBalanceTwice() throws Exception {
        db.update("UPDATE products SET stock=2 WHERE id=?", item);
        race(() -> buy(first), () -> buy(first), ConflictException.class);
        checkPurchase(1, 1, 10);
        assertThat(db.queryForObject("SELECT balance FROM users WHERE id=?", Integer.class, first)).isZero();
    }

    @Test
    void completingTwiceCreditsTheSellerAndRefundsTheFeeOnce() throws Exception {
        long id = buy(first).getId();
        orders.updateStatus(id, "SHIPPED");
        orders.updateStatus(id, "READY_TO_CLAIM");
        race(() -> orders.updateStatus(id, "COMPLETED"), () -> orders.updateStatus(id, "COMPLETED"),
            BadRequestException.class);
        assertThat(db.queryForObject("SELECT sales FROM users WHERE id=?", Integer.class, seller)).isOne();
        assertThat(db.queryForObject("SELECT balance FROM users WHERE id=?", Integer.class, seller)).isEqualTo(12);
        assertThat(db.queryForObject("SELECT creation_fee_refunded FROM products WHERE id=?", Boolean.class, item))
            .isTrue();
    }

    @Test
    void failedInsertRollsBackStockAndDebit() {
        // The destination exceeds varchar(100). The failure happens after both UPDATE statements.
        assertThatThrownBy(() -> orders.createOrder(first, item, "x".repeat(101), 1))
            .isInstanceOf(DataIntegrityViolationException.class);
        checkPurchase(0, 1, 20);
    }
}
