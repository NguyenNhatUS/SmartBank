package com.SmartBank.service;


import com.SmartBank.dto.request.AccountCreateRequest;
import com.SmartBank.dto.response.AccountResponse;
import com.SmartBank.mapper.AccountMapper;
import com.SmartBank.entity.Account;
import com.SmartBank.entity.Customer;
import com.SmartBank.entity.enums.AccountStatus;
import com.SmartBank.entity.enums.AccountType;
import com.SmartBank.repository.AccountRepository;
import com.SmartBank.repository.CustomerRepository;
import com.SmartBank.exception.AppException;
import com.SmartBank.service.impl.AccountServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNull;
import java.math.BigDecimal;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    private Account account;

    private AccountResponse response;

    private AccountCreateRequest request;

    private Customer customer;

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private CustomerRepository customerRepository;

    @Mock
    private AccountMapper mapper;

    @Mock
    private CacheManager cacheManager;

    @InjectMocks
    private AccountServiceImpl service;

    @BeforeEach
    void setUp() {
        customer = Customer
                .builder()
                .id(1L)
                .username("nhat")
                .fullName("Nhat")
                .build();

        account = Account.builder()
                .id(1L)
                .accountNumber("01234")
                .type(AccountType.SAVINGS)
                .balance(BigDecimal.valueOf(10000))
                .status(AccountStatus.ACTIVE)
                .customer(customer)
                .build();

        request = AccountCreateRequest
                .builder()
                .customerId(customer.getId())
                .type(AccountType.SAVINGS)
                .build();


        response = AccountResponse
                .builder()
                .id(1L)
                .accountNumber("01234")
                .type(String.valueOf(AccountType.SAVINGS))
                .balance(BigDecimal.valueOf(100000))
                .status(String.valueOf(AccountStatus.ACTIVE))
                .customerId(1L)
                .customerName("Nhat")
                .build();
    }

    @Test
    public void create_shouldReturnResponse_whenSuccess() {
        when(customerRepository.findById(request.getCustomerId()))
                .thenReturn(Optional.of(customer));

        when(mapper.toEntity(request, customer)).thenReturn(account);

        when(accountRepository.save(account)).thenReturn(account);

        when(mapper.toResponse(account)).thenReturn(response);

        AccountResponse result = service.create(request);


        assertEquals(result.getBalance(), response.getBalance());

        verify(accountRepository, times(1)).save(account);

        verify(mapper, times(1)).toResponse(any(Account.class));
    }

    @Test
    public void create_shouldThrow_whenCustomerNotFound() {
        request.setCustomerId(99L);

        when(customerRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("not found");
    }

    @Test
    public void getById_shouldReturnResponse_whenExists() {
        when(accountRepository.findById(1L)).thenReturn(Optional.of(account));

        when(mapper.toResponse(account)).thenReturn(response);

        AccountResponse result = service.getByID(1L);

        assertEquals(result.getBalance(), response.getBalance());

        assertEquals(result.getCustomerName(), response.getCustomerName());

        verify(mapper, times(1)).toResponse(account);
    }

    @Test
    public void freeze_shouldFreezeResponse_whenSuccess() {
        when(accountRepository.findById(account.getId())).thenReturn(Optional.of(account));

        when(accountRepository.save(any(Account.class))).thenReturn(account);

        response.setStatus(String.valueOf(AccountStatus.FROZEN));

        when(mapper.toResponse(account)).thenReturn(response);

        AccountResponse result = service.freeze(account.getId());

        assertEquals(String.valueOf(AccountStatus.FROZEN), result.getStatus());

        verify(accountRepository, times(1)).save(account);
    }


    @Test
    public void close_shouldCloseResponse_whenSuccess() {
        when(accountRepository.findById(account.getId())).thenReturn(Optional.of(account));

        when(accountRepository.save(any(Account.class))).thenReturn(account);

        response.setStatus(String.valueOf(AccountStatus.CLOSED));

        when(mapper.toResponse(account)).thenReturn(response);

        AccountResponse result = service.close(account.getId());

        assertEquals(String.valueOf(AccountStatus.CLOSED), result.getStatus());

        verify(accountRepository, times(1)).save(account);

        verify(mapper, times(1)).toResponse(account);
    }

    @Test
    void freezeAndCreate_shouldEvictOnlyAffectedCacheKeys() {
        ConcurrentMapCacheManager realCacheManager = new ConcurrentMapCacheManager(
                "accounts", "accounts_customers", "customers");
        AccountServiceImpl serviceWithCache = new AccountServiceImpl(
                accountRepository, mapper, customerRepository, realCacheManager);

        realCacheManager.getCache("accounts").put("id:1", "cached-acc-1");
        realCacheManager.getCache("accounts").put("id:99", "cached-acc-99");
        realCacheManager.getCache("accounts").put("user:nhat", "cached-user-nhat");
        realCacheManager.getCache("accounts").put("user:other", "cached-user-other");
        realCacheManager.getCache("accounts_customers").put(1L, "cached-cust-1-accs");
        realCacheManager.getCache("accounts_customers").put(2L, "cached-cust-2-accs");
        realCacheManager.getCache("customers").put(1L, "cached-cust-1");
        realCacheManager.getCache("customers").put(2L, "cached-cust-2");

        when(accountRepository.findById(1L)).thenReturn(Optional.of(account));
        when(accountRepository.save(account)).thenReturn(account);
        when(mapper.toResponse(account)).thenReturn(response);

        serviceWithCache.freeze(1L);

        assertNull(realCacheManager.getCache("accounts").get("id:1"));
        assertNull(realCacheManager.getCache("accounts").get("user:nhat"));
        assertNull(realCacheManager.getCache("accounts_customers").get(1L));
        assertEquals("cached-cust-1", realCacheManager.getCache("customers").get(1L).get());
        assertEquals("cached-acc-99", realCacheManager.getCache("accounts").get("id:99").get());
        assertEquals("cached-user-other", realCacheManager.getCache("accounts").get("user:other").get());

        // Creating a new account must also evict customers cache (totalAccounts changes)
        realCacheManager.getCache("accounts").put("user:nhat", "cached-user-nhat");
        realCacheManager.getCache("accounts_customers").put(1L, "cached-cust-1-accs");
        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));
        when(mapper.toEntity(request, customer)).thenReturn(account);

        serviceWithCache.create(request);

        assertNull(realCacheManager.getCache("customers").get(1L));
        assertNull(realCacheManager.getCache("accounts_customers").get(1L));
        assertNull(realCacheManager.getCache("accounts").get("user:nhat"));
        assertEquals("cached-cust-2", realCacheManager.getCache("customers").get(2L).get());
        assertEquals("cached-cust-2-accs", realCacheManager.getCache("accounts_customers").get(2L).get());
    }




}