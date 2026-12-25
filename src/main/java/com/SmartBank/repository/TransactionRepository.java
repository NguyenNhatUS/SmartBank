package com.SmartBank.repository;

import com.SmartBank.entity.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    @Query(value = """
            SELECT id
            FROM (
                SELECT id, created_at FROM transactions WHERE source_account = :accountId
                UNION ALL
                SELECT id, created_at FROM transactions WHERE target_account = :accountId
            ) statement_ids
            ORDER BY created_at DESC, id ASC
            LIMIT :limit OFFSET :offset
            """, nativeQuery = true)
    List<Long> findStatementIdsByAccountId(
            @Param("accountId") Long accountId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Query(value = """
            SELECT (SELECT COUNT(*) FROM transactions WHERE source_account = :accountId)
                 + (SELECT COUNT(*) FROM transactions WHERE target_account = :accountId)
            """, nativeQuery = true)
    long countStatementByAccountId(@Param("accountId") Long accountId);

    @Query("""
            SELECT t FROM Transaction t
            JOIN FETCH t.sourceAccount
            LEFT JOIN FETCH t.targetAccount
            WHERE t.id IN :ids
            ORDER BY t.createdAt DESC, t.id ASC
            """)
    List<Transaction> findAllByIdsWithAccounts(@Param("ids") List<Long> ids);
}
