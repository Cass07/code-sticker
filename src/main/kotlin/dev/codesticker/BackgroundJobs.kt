package dev.codesticker

import kotlinx.coroutines.Job
import java.util.Collections

/** 진행 중인 백그라운드 작업. 테스트가 작업이 모두 끝날 때까지 기다리는 데 쓴다. */
internal class BackgroundJobs {
    private val jobs = Collections.synchronizedList(ArrayList<Job>())

    /** 작업을 기록하고, 끝나면 기록에서 지운다. */
    fun track(job: Job) {
        jobs += job
        job.invokeOnCompletion { jobs -= job }
    }

    fun hasActive(): Boolean = synchronized(jobs) { jobs.any { it.isActive } }
}
