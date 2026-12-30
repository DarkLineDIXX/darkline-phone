// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DiagnosticBreadcrumbRingTest {
    @Test fun concurrentReadersAndWritersDoNotDropOperationStages() {
        repeat(40) {
            val ring = DiagnosticBreadcrumbRing()
            val gate = CountDownLatch(1)
            val readerReady = CountDownLatch(1)
            val writersDone = CountDownLatch(2)
            val reading = AtomicBoolean(true)
            val failed = AtomicReference<Throwable?>(null)
            val reads = AtomicInteger()
            val stages = DiagnosticStage.values().take(12)
            val reader = Thread {
                try {
                    gate.await()
                    do {
                        val s = ring.snapshot()
                        check(s.size <= DiagnosticPrivacy.MAX_EVENTS)
                        check(s.zipWithNext().all { (a,b) -> requireNotNull(a.sequence) + 1 == b.sequence })
                        reads.incrementAndGet()
                        readerReady.countDown()
                        Thread.yield()
                    } while(reading.get())
                } catch(t:Throwable) { failed.compareAndSet(null,t);readerReady.countDown() }
            }.apply { isDaemon = true;start() }
            val writers = (1..2).map { id ->
                Thread {
                    try {
                        gate.await()
                        check(readerReady.await(2,TimeUnit.SECONDS))
                        for(stage in stages) {
                            ring.record(Breadcrumb(DiagnosticEvent.NOISE_REFERENCE_PLAYBACK, 0L,
                                operation=id, stage=stage, outcome=DiagnosticOutcome.OK))
                            Thread.yield()
                        }
                    } catch(t:Throwable) { failed.compareAndSet(null,t) }
                    finally { writersDone.countDown() }
                }.apply { isDaemon = true;start() }
            }
            gate.countDown()
            try {
                assertTrue("Concurrent fixture writers finished",writersDone.await(3,TimeUnit.SECONDS))
                failed.get()?.let { throw AssertionError("Reader or writer failed",it) }
                val snapshot = ring.snapshot()
                assertEquals(2*stages.size,snapshot.size)
                assertEquals((1..snapshot.size).toList(),snapshot.map { it.sequence })
                for(id in 1..2) assertEquals(stages,snapshot.filter{it.operation==id}.map{it.stage})
                assertTrue(reads.get()>0)
            } finally {
                reading.set(false); reader.join(1000); writers.forEach { it.join(1000) }
            }
            failed.get()?.let { throw AssertionError("Reader or writer failed",it) }
        }
    }

    @Test fun retentionRemainsBoundedAndPublishedHistoryCannotMutate() {
        val ring = DiagnosticBreadcrumbRing()
        repeat(DiagnosticPrivacy.MAX_EVENTS) {
            ring.record(Breadcrumb(DiagnosticEvent.HOME,0L))
        }
        val before = ring.snapshot()
        repeat(10) { ring.record(Breadcrumb(DiagnosticEvent.REPORT_OPEN,0L)) }
        val after = ring.snapshot()
        assertEquals(DiagnosticPrivacy.MAX_EVENTS,before.size)
        assertEquals(1,before.first().sequence)
        assertEquals(DiagnosticPrivacy.MAX_EVENTS,after.size)
        assertEquals(11,after.first().sequence)
        assertEquals(DiagnosticPrivacy.MAX_EVENTS+10,after.last().sequence)
        try {
            (after as MutableList<Breadcrumb>).clear()
            fail("Published history must be immutable")
        } catch(_:UnsupportedOperationException) { }
        assertEquals(DiagnosticPrivacy.MAX_EVENTS,ring.snapshot().size)
    }
}
