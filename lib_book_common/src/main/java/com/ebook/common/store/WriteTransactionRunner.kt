package com.ebook.common.store

/** 同一笔 Room 事务内读取快照、校验归属并提交关联写入。 */
interface WriteTransactionRunner {
    suspend fun <R> run(block: suspend () -> R): R
}
