package com.ebook.common.testing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.rules.ExternalResource

/** 等后台协程退出后再恢复 Main，避免迟到的回调落到下一条用例。 */
class ViewModelRule : ExternalResource() {
    val dispatcher = StandardTestDispatcher()
    private val jobs = mutableListOf<Job>()

    fun track(model: ViewModel) {
        jobs += model.viewModelScope.coroutineContext.job
    }

    override fun before() = Dispatchers.setMain(dispatcher)

    override fun after() {
        try {
            jobs.forEach { it.cancel() }
            runTest(dispatcher) { jobs.joinAll() }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
