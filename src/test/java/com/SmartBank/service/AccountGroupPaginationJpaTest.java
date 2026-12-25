package com.SmartBank.service;

import com.SmartBank.dto.response.AccountResponse;
import com.SmartBank.dto.response.CustomerAccountResponse;
import com.SmartBank.dto.response.PageResponse;
import com.SmartBank.dto.response.TransactionResponse;
import com.SmartBank.entity.Account;
import com.SmartBank.entity.Customer;
import com.SmartBank.entity.Transaction;
import com.SmartBank.entity.enums.AccountStatus;
import com.SmartBank.entity.enums.AccountType;
import com.SmartBank.entity.enums.CustomerStatus;
import com.SmartBank.entity.enums.TransactionType;
import com.SmartBank.mapper.AccountMapper;
import com.SmartBank.mapper.TransactionMapper;
import com.SmartBank.service.impl.AccountServiceImpl;
import com.SmartBank.service.impl.TransactionServiceImpl;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch=true",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.SQL=OFF",
        "logging.level.org.hibernate.stat=OFF",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=OFF"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@Import({AccountServiceImpl.class, TransactionServiceImpl.class, AccountGroupPaginationJpaTest.Config.class})
class AccountGroupPaginationJpaTest {
    @Autowired private EntityManager entityManager;
    @Autowired private AccountService service;
    @Autowired private TransactionService transactionService;

    @Test
    void pagesCustomerGroupsWithoutSplittingOrLoadingTheirCollections() {
        Customer first = persistCustomer("first", CustomerStatus.ACTIVE);
        Customer second = persistCustomer("second", CustomerStatus.ACTIVE);
        Customer third = persistCustomer("third", CustomerStatus.LOCKED);
        persistAccount(first, "1000000001");
        // More accounts than the page size: pagination must still count customers.
        persistAccount(third, "1000000002");
        persistAccount(third, "1000000003");
        persistAccount(third, "1000000004");
        entityManager.flush();
        entityManager.clear();
        var statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        PageResponse<CustomerAccountResponse> page = service.findAllGroupedByCustomer(0, 2);

        assertThat(page.getContent()).extracting(CustomerAccountResponse::getCustomerId)
                .containsExactly(third.getId(), second.getId());
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getTotalPages()).isEqualTo(2);
        assertThat(page.isLast()).isFalse();
        assertThat(page.getContent().getFirst().getAccounts()).extracting(AccountResponse::getAccountNumber)
                .containsExactly("1000000002", "1000000003", "1000000004");
        assertThat(page.getContent().getFirst().getAccounts()).allSatisfy(account -> {
            assertThat(account.getCustomerId()).isEqualTo(third.getId());
            assertThat(account.getCustomerName()).isEqualTo("third");
        });
        assertThat(page.getContent().get(1).getAccounts()).isEmpty();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(3);
        assertThat(Hibernate.isInitialized(entityManager.find(Customer.class, third.getId()).getAccountList())).isFalse();

        PageResponse<CustomerAccountResponse> last = service.findAllGroupedByCustomer(1, 2);
        assertThat(last.getContent()).extracting(CustomerAccountResponse::getCustomerId).containsExactly(first.getId());
        assertThat(last.getContent().getFirst().getAccounts()).extracting(AccountResponse::getAccountNumber)
                .containsExactly("1000000001");
        assertThat(last.getPageSize()).isEqualTo(2);
        assertThat(last.isLast()).isTrue();
    }

    @Test
    void emptyDatabaseReturnsEmptyPage() {
        PageResponse<CustomerAccountResponse> page = service.findAllGroupedByCustomer(0, 10);
        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isZero();
        assertThat(page.getTotalPages()).isZero();
        assertThat(page.isLast()).isTrue();
    }

    @Test
    void subsequentRequestSeesNewAccount() {
        Customer customer = persistCustomer("customer", CustomerStatus.ACTIVE);
        entityManager.flush();
        entityManager.clear();
        assertThat(service.findAllGroupedByCustomer(0, 10).getContent().getFirst().getAccounts()).isEmpty();

        persistAccount(entityManager.getReference(Customer.class, customer.getId()), "1000000005");
        entityManager.flush();
        entityManager.clear();
        assertThat(service.findAllGroupedByCustomer(0, 10).getContent().getFirst().getAccounts())
                .extracting(AccountResponse::getAccountNumber).containsExactly("1000000005");
    }

    @Test
    void statementUsesTwoStepUnionAllWithoutNPlusOneAndPreservesOrdering() {
        Customer alice = persistCustomer("alice_stmt", CustomerStatus.ACTIVE);
        Customer bob = persistCustomer("bob_stmt", CustomerStatus.ACTIVE);
        Customer charlie = persistCustomer("charlie_stmt", CustomerStatus.ACTIVE);
        Account accA = persistAccount(alice, "2000000001");
        Account accB = persistAccount(bob, "2000000002");
        Account accC = persistAccount(charlie, "2000000003");

        LocalDateTime t1 = LocalDateTime.of(2026, 10, 1, 10, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 10, 2, 10, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 10, 3, 10, 0);
        // Outgoing transfer (accA as source)
        persistTransaction("TXN_OUT", TransactionType.TRANSFER, accA, accB, t2);
        // Incoming transfer (accA as target)
        persistTransaction("TXN_IN", TransactionType.TRANSFER, accC, accA, t3);
        // Deposit on accA (target is null)
        persistTransaction("TXN_DEP", TransactionType.DEPOSIT, accA, null, t1);
        // Unrelated transaction between bob and charlie
        persistTransaction("TXN_OTHER", TransactionType.TRANSFER, accB, accC, t3);
        entityManager.flush();
        entityManager.clear();

        var statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        PageResponse<TransactionResponse> page0 = transactionService.getAccountStatement("2000000001", 0, 2);

        assertThat(page0.getContent()).extracting(TransactionResponse::getTransactionCode)
                .containsExactly("TXN_IN", "TXN_OUT");
        assertThat(page0.getContent().getFirst().getSourceAccountNumber()).isEqualTo("2000000003");
        assertThat(page0.getContent().getFirst().getTargetAccountNumber()).isEqualTo("2000000001");
        assertThat(page0.getTotalElements()).isEqualTo(3);
        assertThat(page0.getTotalPages()).isEqualTo(2);
        assertThat(page0.isLast()).isFalse();
        // 1 account lookup + 1 covering count + 1 UNION ALL id page + 1 JOIN FETCH batch (no N+1)
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(4);

        statistics.clear();
        PageResponse<TransactionResponse> outOfRange = transactionService.getAccountStatement("2000000001", 5, 2);
        assertThat(outOfRange.getContent()).isEmpty();
        assertThat(outOfRange.getTotalElements()).isEqualTo(3);
        assertThat(outOfRange.getTotalPages()).isEqualTo(2);
        assertThat(outOfRange.isLast()).isTrue();
        // Skips ID query and entity fetch when offset >= totalElements
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
    }

    @Test
    void freezeEvictsCachedAccountDetail() {
        Customer owner = persistCustomer("cache_owner", CustomerStatus.ACTIVE);
        Account acc = persistAccount(owner, "3000000001");
        entityManager.flush();
        entityManager.clear();

        assertThat(service.getByID(acc.getId()).getStatus()).isEqualTo(AccountStatus.ACTIVE.name());
        service.freeze(acc.getId());
        entityManager.flush();
        entityManager.clear();

        assertThat(service.getByID(acc.getId()).getStatus()).isEqualTo(AccountStatus.FROZEN.name());
    }

    private Customer persistCustomer(String username, CustomerStatus status) {
        Customer customer = Customer.builder().username(username).fullName(username)
                .password("test-hash").status(status).build();
        entityManager.persist(customer);
        return customer;
    }

    private Account persistAccount(Customer customer, String number) {
        Account account = Account.builder().customer(customer).accountNumber(number)
                .type(AccountType.CHECKING).build();
        entityManager.persist(account);
        return account;
    }

    private void persistTransaction(
            String code, TransactionType type, Account source, Account target, LocalDateTime createdAt) {
        entityManager.persist(Transaction.builder()
                .transactionCode(code)
                .type(type)
                .amount(new BigDecimal("10000.00"))
                .sourceAccount(source)
                .targetAccount(target)
                .createdAt(createdAt)
                .build());
    }

    @TestConfiguration
    @EnableCaching
    static class Config {
        @Bean AccountMapper accountMapper() { return Mappers.getMapper(AccountMapper.class); }
        @Bean TransactionMapper transactionMapper() { return Mappers.getMapper(TransactionMapper.class); }
        @Bean CacheManager cacheManager() {
            return new ConcurrentMapCacheManager("accounts", "accounts_customers", "customers");
        }
    }
}
