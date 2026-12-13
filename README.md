# Marketplace API

[![CI](https://github.com/Awvyyy/marketplaceAPI/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Awvyyy/marketplaceAPI/actions/workflows/ci.yml) · [MIT License](LICENSE)

A Java 17 REST API for listing products and processing orders. Built with Spring Boot 4, MyBatis and PostgreSQL. The project explores how stock, payments and seller fees change as an order moves from purchase to pickup.

[Quick start](#quick-start) · [Try an order](#try-an-order) · [Endpoints](#endpoints) · [Tests](#tests)

## Order lifecycle

`ORDERED` → `SHIPPED` → `READY_TO_CLAIM` → `COMPLETED`

| Step | What changes |
| --- | --- |
| List a product | Sellers with fewer than two sales pay a deposit equal to the unit price. Other sellers list for free. |
| Place an order | [OrderService](src/main/java/com/example/demo/service/OrderService.java) checks the buyer, stock and funds. It debits the buyer, reduces stock and inserts the order in one transaction. |
| Ship and prepare for pickup | Each update advances exactly one step. Skipping a step returns HTTP 400. |
| Complete the order | The seller receives the order total and gains one sale. Any outstanding listing deposit is refunded and marked as returned. |

For example, a new seller lists three keyboards at €95 each. Listing costs €95. When a buyer purchases two, the API charges €190 and leaves one keyboard in stock. Completing that order credits the seller €285, including the €95 deposit.

## Quick start

> [!WARNING]
> Use a dedicated, disposable database. On startup, [data.sql](src/main/resources/data.sql) clears the orders, products and users tables, resets their IDs and loads sample data. The Spring context test also runs this initialization.

Install JDK 17 and Docker. From the repository root, start a local PostgreSQL instance using the demo values in [application.properties](src/main/resources/application.properties).

```sh
docker run --name marketplace-postgres -d -p 127.0.0.1:5432:5432 -e POSTGRES_DB=marketplace_db -e POSTGRES_USER=marketplace_user -e POSTGRES_PASSWORD=marketplace_pass postgres:17-alpine
docker exec marketplace-postgres pg_isready -U marketplace_user -d marketplace_db
```

Once PostgreSQL accepts connections, run `sh gradlew bootRun` or `.\gradlew.bat bootRun` in PowerShell. Open [the product catalog](http://localhost:8080/products).

[The schema](src/main/resources/schema.sql) defines users, products and orders. The seed script uses PostgreSQL's `pgcrypto` extension for sample password hashes.

## Try an order

With freshly seeded data, buyer 2 can buy one unit of product 1 from seller 1. In a second PowerShell terminal, run the following commands.

```powershell
$api = 'http://localhost:8080'
$body = @{ buyerId = 2; productId = 1; destination = 'EE'; amount = 1 } | ConvertTo-Json
$order = Invoke-RestMethod "$api/orders" -Method Post -ContentType 'application/json' -Body $body
$order

foreach ($state in 'SHIPPED', 'READY_TO_CLAIM', 'COMPLETED') {
    $change = @{ status = $state } | ConvertTo-Json
    Invoke-RestMethod "$api/orders/$($order.id)/status" -Method Patch -ContentType 'application/json' -Body $change
}
```

Check `GET /products/1` for the remaining stock and `GET /users/1` for the seller’s balance and sales count.

## Endpoints

| Resource | Read | Write |
| --- | --- | --- |
| Accounts | `GET /users`, `GET /users/{id}` | `POST /auth/registration`, `POST /auth/login` |
| Products | `GET /products`, `GET /products/{id}`, `GET /users/{id}/products` | `POST /products` |
| Orders | `GET /orders`, `GET /orders/{id}`, `GET /users/{id}/orders` | `POST /orders`, `PATCH /orders/{id}/status` |

<details>
<summary>Example JSON requests</summary>

Register an account with `POST /auth/registration`.

```json
{"name":"alex","password":"demo-password","country":"EE"}
```

Sign in with a seeded account using `POST /auth/login`.

```json
{"name":"michael","password":"michael123"}
```

List a product with `POST /products`.

```json
{"sellerId":1,"title":"Mechanical keyboard","description":"US layout","price":95.00,"stock":5}
```

</details>

Passwords use BCrypt. [Spring Security](src/main/java/com/example/demo/config/SecurityConfig.java) permits anonymous access to the demo endpoints, including writes. Keep the application local.

The [controllers](src/main/java/com/example/demo/controller) validate requests and return JSON errors. Expect HTTP 400 for invalid input or transitions, 404 for a missing record and 409 for conflicts such as insufficient stock, insufficient funds or buying your own listing.

## Tests

With the disposable database running, use `sh gradlew check` or `.\gradlew.bat check`. [GitHub Actions](.github/workflows/ci.yml) runs the same checks against a fresh PostgreSQL 17 service.

- [PostgreSQL transaction tests](src/test/java/com/example/demo/service/OrderTransactionTest.java) race two buyers for the last unit, spend one balance twice, complete the same order concurrently and force a failed insert. The service locks the order before a transition and the account before the product when changing balances and stock. Ordinary reads stay unlocked.
- [Order tests](src/test/java/com/example/demo/service/OrderServiceTest.java) cover stock, balances, status transitions and deposit refunds.
- [Product tests](src/test/java/com/example/demo/service/ProductServiceTest.java) cover the seller’s listing fee.
- [User tests](src/test/java/com/example/demo/service/UserServiceTest.java) cover account operations.
- [Application startup](src/test/java/com/example/demo/Demo1ApplicationTests.java) checks that the Spring context loads with the database.
