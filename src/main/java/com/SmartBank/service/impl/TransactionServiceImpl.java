package com.SmartBank.service.impl;

import com.SmartBank.dto.request.DepositWithDrawRequest;
import com.SmartBank.dto.request.TransferRequest;
import com.SmartBank.dto.response.PageResponse;
import com.SmartBank.dto.response.TransactionResponse;
import com.SmartBank.entity.Account;
import com.SmartBank.entity.Customer;
import com.SmartBank.entity.Transaction;
import com.SmartBank.entity.enums.AccountStatus;
import com.SmartBank.entity.enums.TransactionType;
import com.SmartBank.exception.AppException;
import com.SmartBank.exception.ErrorCode;
import com.SmartBank.mapper.TransactionMapper;
import com.SmartBank.repository.AccountRepository;
import com.SmartBank.repository.TransactionRepository;
import com.SmartBank.service.TransactionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;


@Service
@RequiredArgsConstructor
public class TransactionServiceImpl implements TransactionService {

    private static final int MAX_PAGE_SIZE = 100;

    private final TransactionRepository transactionRepository;
    private final AccountRepository accountRepository;
    private final TransactionMapper mapper;
    private final CacheManager cacheManager;

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('ADMIN', 'EMPLOYEE') or @accountSecurity.isOwnerByAccountNumber(#request.accountNumber, authentication)")
    public TransactionResponse deposit(@Valid DepositWithDrawRequest request) {
        if (request.getAccountNumber() == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }
        Account account = accountRepository.findByAccountNumberWithLock(request.getAccountNumber());

        if (account == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }

        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.ACCOUNT_INACTIVE);
        }

        account.setBalance(account.getBalance().add(request.getAmount()));
        accountRepository.save(account);

        Transaction transaction = Transaction.builder()
                .transactionCode(generateTransactionCode())
                .type(TransactionType.DEPOSIT)
                .amount(request.getAmount())
                .description(request.getDescription())
                .sourceAccount(account)
                .targetAccount(null)
                .build();

        Transaction savedTransaction = transactionRepository.save(transaction);
        evictAccountCaches(account);

        return mapper.toResponse(savedTransaction);
    }

    private String generateTransactionCode() {
        return "TXN" + System.currentTimeMillis();
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('ADMIN', 'EMPLOYEE') or @accountSecurity.isOwnerByAccountNumber(#request.accountNumber, authentication)")
    public TransactionResponse withdraw(@Valid DepositWithDrawRequest request) {
        if (request.getAccountNumber() == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }
        Account account = accountRepository.findByAccountNumberWithLock(request.getAccountNumber());

        if (account == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }

        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.ACCOUNT_INACTIVE);
        }

        if (account.getBalance().subtract(request.getAmount()).compareTo(BigDecimal.ZERO) < 0) {
            throw new AppException(ErrorCode.INVALID_TRANSACTION_AMOUNT);
        }

        account.setBalance(account.getBalance().subtract(request.getAmount()));
        accountRepository.save(account);

        Transaction transaction = Transaction.builder()
                .transactionCode(generateTransactionCode())
                .type(TransactionType.WITHDRAW)
                .amount(request.getAmount())
                .description(request.getDescription())
                .sourceAccount(account)
                .targetAccount(null)
                .build();

        Transaction savedTransaction = transactionRepository.save(transaction);
        evictAccountCaches(account);

        return mapper.toResponse(savedTransaction);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('ADMIN', 'EMPLOYEE') or @accountSecurity.isOwnerByAccountNumber(#request.sourceAccountNumber, authentication)")
    public TransactionResponse transfer(@Valid TransferRequest request) {
        if (request.getSourceAccountNumber() == null || request.getTargetAccountNumber() == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }

        if (request.getSourceAccountNumber().equals(request.getTargetAccountNumber())) {
            throw new AppException(ErrorCode.SAME_ACCOUNT_TRANSFER);
        }

        // Lock in sorted order to avoid deadlock
        String firstLockNum = request.getSourceAccountNumber().compareTo(request.getTargetAccountNumber()) < 0
                ? request.getSourceAccountNumber() : request.getTargetAccountNumber();
        String secondLockNum = request.getSourceAccountNumber().compareTo(request.getTargetAccountNumber()) < 0
                ? request.getTargetAccountNumber() : request.getSourceAccountNumber();

        Account firstLock = accountRepository.findByAccountNumberWithLock(firstLockNum);
        Account secondLock = accountRepository.findByAccountNumberWithLock(secondLockNum);

        Account source = request.getSourceAccountNumber().equals(firstLockNum) ? firstLock : secondLock;
        Account target = request.getTargetAccountNumber().equals(firstLockNum) ? firstLock : secondLock;

        if (source == null || target == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }

        if (source.getStatus() != AccountStatus.ACTIVE || target.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.ACCOUNT_INACTIVE);
        }

        if (source.getBalance().compareTo(request.getAmount()) < 0) {
            throw new AppException(ErrorCode.INVALID_TRANSACTION_AMOUNT);
        }

        source.setBalance(source.getBalance().subtract(request.getAmount()));
        target.setBalance(target.getBalance().add(request.getAmount()));

        accountRepository.save(source);
        accountRepository.save(target);

        Transaction transaction = Transaction.builder()
                .transactionCode(generateTransactionCode())
                .type(TransactionType.TRANSFER)
                .amount(request.getAmount())
                .description(request.getDescription())
                .sourceAccount(source)
                .targetAccount(target)
                .build();

        Transaction savedTransaction = transactionRepository.save(transaction);
        evictAccountCaches(source);
        evictAccountCaches(target);

        return mapper.toResponse(savedTransaction);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<TransactionResponse> getAccountStatement(String accountNumber, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        Account account = accountNumber == null ? null : accountRepository.findByAccountNumber(accountNumber);
        if (account == null) {
            throw new AppException(ErrorCode.ACCOUNT_NOT_FOUND);
        }

        Pageable pageable = PageRequest.of(page, size);
        long totalElements = transactionRepository.countStatementByAccountId(account.getId());
        long offset = (long) page * size;

        List<TransactionResponse> content;
        if (totalElements == 0 || offset >= totalElements) {
            content = List.of();
        } else {
            List<Long> statementIds = transactionRepository.findStatementIdsByAccountId(account.getId(), size, offset);
            content = statementIds.isEmpty() ? List.of()
                    : transactionRepository.findAllByIdsWithAccounts(statementIds).stream()
                            .map(mapper::toResponse)
                            .toList();
        }

        Page<TransactionResponse> responsePage = new PageImpl<>(content, pageable, totalElements);
        return PageResponse.from(responsePage);
    }

    private void evictAccountCaches(Account account) {
        if (cacheManager == null || account == null) {
            return;
        }
        if (account.getId() != null) {
            evict("accounts", "id:" + account.getId());
        }
        Customer customer = account.getCustomer();
        if (customer != null) {
            evict("accounts_customers", customer.getId());
            if (customer.getUsername() != null) {
                evict("accounts", "user:" + customer.getUsername());
            }
        }
    }

    private void evict(String cacheName, Object key) {
        if (cacheManager == null || key == null) {
            return;
        }
        Cache cache = cacheManager.getCache(cacheName);
        if (cache != null) {
            cache.evict(key);
        }
    }
}
