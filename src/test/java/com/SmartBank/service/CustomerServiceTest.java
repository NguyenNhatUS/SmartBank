package com.SmartBank.service;

import com.SmartBank.dto.request.CustomerRequest;
import com.SmartBank.dto.response.CustomerResponse;
import com.SmartBank.mapper.CustomerMapper;
import com.SmartBank.mapper.AccountMapper;
import org.mapstruct.factory.Mappers;
import com.SmartBank.entity.Customer;
import com.SmartBank.entity.enums.CustomerStatus;
import com.SmartBank.repository.CustomerRepository;
import com.SmartBank.repository.EmployeeRepository;
import com.SmartBank.service.impl.CustomerServiceImpl;
import com.SmartBank.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import com.SmartBank.entity.Account;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;


@ExtendWith(MockitoExtension.class)
class CustomerServiceTest {
    @Mock private EmployeeRepository employeeRepository;

    @Mock
    private CustomerRepository customerRepository;

    @Mock
    private CustomerMapper customerMapper;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private CacheManager cacheManager;

    @InjectMocks
    private CustomerServiceImpl service;

    private CustomerRequest request;
    private Customer customer;
    private CustomerResponse response;

    @BeforeEach
    void setUp() {
        request = CustomerRequest.builder()
                .fullName("Nguyen Van A")
                .email("a@gmail.com")
                .phone("0901234567")
                .address("HCM")
                .dateOfBirth(LocalDate.of(2000, 1, 1))
                .username("nva")
                .password("password123")
                .build();

        customer = Customer.builder()
                .id(1L)
                .fullName("Nguyen Van A")
                .email("a@gmail.com")
                .phone("0901234567")
                .username("nva")
                .password("encoded_password")
                .status(CustomerStatus.ACTIVE)
                .build();

        response = CustomerResponse.builder()
                .id(1L)
                .fullName("Nguyen Van A")
                .email("a@gmail.com")
                .build();
    }

    @Test
    public void create_shouldReturnResponse_whenValidRequest() {
        when(customerRepository.existsByEmail(request.getEmail())).thenReturn(false);

        when(customerRepository.existsByPhone(request.getPhone())).thenReturn(false);

        when(customerRepository.existsByUsername(request.getUsername())).thenReturn(false);

        when(customerMapper.toEntity(request)).thenReturn(customer);

        when(passwordEncoder.encode(request.getPassword())).thenReturn("encoded_password");

        when(customerRepository.save(customer)).thenReturn(customer);

        when(customerMapper.toResponse(customer)).thenReturn(response);

        CustomerResponse result = service.create(request);

        assertEquals(response.getFullName(), result.getFullName());
        assertEquals(response.getId(), result.getId());

        verify(customerRepository, times(1)).save(any(Customer.class));

        verify(customerMapper, times(1)).toResponse(customer);
    }

    @Test
    void createRejectsUsernameAlreadyOwnedByEmployee() {
        when(employeeRepository.findByUsername(request.getUsername()))
                .thenReturn(Optional.of(new com.SmartBank.entity.Employee()));

        assertThatThrownBy(() -> service.create(request)).isInstanceOfSatisfying(AppException.class,
                error -> assertEquals(com.SmartBank.exception.ErrorCode.USERNAME_ALREADY_EXISTS, error.getErrorCode()));

        verify(customerRepository, never()).save(any());
        verifyNoInteractions(customerMapper, passwordEncoder);
    }

    @Test
    void create_shouldPersistEnabledCustomer_usingGeneratedMapper() {
        CustomerServiceImpl serviceWithRealMapper = new CustomerServiceImpl(
                customerRepository, employeeRepository, Mappers.getMapper(CustomerMapper.class),
                mock(AccountMapper.class), passwordEncoder, cacheManager);
        when(passwordEncoder.encode(request.getPassword())).thenReturn("encoded_password");
        when(customerRepository.save(any(Customer.class))).thenAnswer(invocation -> invocation.getArgument(0));

        serviceWithRealMapper.create(request);

        verify(customerRepository).save(argThat(created -> created.isEnabled()
                && "encoded_password".equals(created.getPassword())
                && request.getUsername().equals(created.getUsername())));
    }

    @Test
    public void geById_shouldReturnResponse_whenExists() {
        // Arrange
        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));

        when(customerMapper.toResponse(customer)).thenReturn(response);

        // Act
        CustomerResponse result = service.getById(1L);

        // Assert
        assert(result.getFullName()).equals(response.getFullName());

        verify(customerRepository, times(1)).findById(1L);

        verify(customerMapper, times(1)).toResponse(customer);
    }

    @Test
    public void create_shouldThrow_whenEmailExists() {
        when(customerRepository.existsByEmail(request.getEmail())).thenReturn(true);

        assertThatThrownBy(() -> service.create(request)).isInstanceOf(AppException.class)
                .hasMessageContaining("Email");

        verify(customerRepository, never()).save(customer);
    }

    @Test
    public void create_shouldThrow_whenPhoneExists() {
        when(customerRepository.existsByEmail(request.getEmail())).thenReturn(false);

        when(customerRepository.existsByPhone(request.getPhone())).thenReturn(true);

        assertThatThrownBy(() -> service.create(request)).isInstanceOf(AppException.class)
                .hasMessageContaining("Phone");

        verify(customerRepository, never()).save(customer);
    }

    @Test
    public void getById_shouldThrow_whenCustomerNotFound() {
        when(customerRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(99L))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("not found");
    }

    @Test
    public void deleteById_shouldThrow_whenCustomerNotFound() {
        when(customerRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteById(99L))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("not found");
    }

    @Test
    public void deleteById_shouldLockCustomer_whenExists() {
        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));

        service.deleteById(1L);

        assertEquals(customer.getStatus(), CustomerStatus.LOCKED);

        verify(customerRepository, times(1)).save(customer);

    }

    @Test
    void update_shouldEvictAffectedAccountCaches_withoutClearingUnrelatedEntries() {
        ConcurrentMapCacheManager realCacheManager = new ConcurrentMapCacheManager(
                "accounts", "accounts_customers", "customers");
        CustomerServiceImpl serviceWithCache = new CustomerServiceImpl(
                customerRepository, employeeRepository, customerMapper, mock(AccountMapper.class),
                passwordEncoder, realCacheManager);

        Account ownedAccount = Account.builder().id(10L).accountNumber("1000000010").build();
        customer.setAccountList(List.of(ownedAccount));
        realCacheManager.getCache("accounts").put("id:10", "stale-detail");
        realCacheManager.getCache("accounts").put("id:99", "other-detail");
        realCacheManager.getCache("accounts").put("user:nva", "stale-list");
        realCacheManager.getCache("accounts").put("user:other", "other-list");
        realCacheManager.getCache("accounts_customers").put(1L, "stale-customer-accounts");
        realCacheManager.getCache("accounts_customers").put(2L, "other-customer-accounts");

        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));
        when(customerMapper.toResponse(customer)).thenReturn(response);

        serviceWithCache.update(1L, request);

        assertEquals(null, realCacheManager.getCache("accounts").get("id:10"));
        assertEquals(null, realCacheManager.getCache("accounts").get("user:nva"));
        assertEquals(null, realCacheManager.getCache("accounts_customers").get(1L));
        assertEquals("other-detail", realCacheManager.getCache("accounts").get("id:99").get());
        assertEquals("other-list", realCacheManager.getCache("accounts").get("user:other").get());
        assertEquals("other-customer-accounts", realCacheManager.getCache("accounts_customers").get(2L).get());
    }


}
