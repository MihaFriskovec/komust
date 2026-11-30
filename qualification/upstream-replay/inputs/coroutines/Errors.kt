/*
 * Copyright 2016-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license.
 */
@file:OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
@file:JvmMultifileClass
@file:JvmName("FlowKt")

package kotlinx.coroutines.flow

import kotlinx.coroutines.*
import kotlinx.coroutines.internal.*
import kotlin.coroutines.*
import kotlin.jvm.*



































































private fun Throwable.isCancellationCause(coroutineContext: CoroutineContext): Boolean {
    val job = coroutineContext[Job]
    if (job == null || !job.isCancelled) return false
    return unwrap(job.getCancellationException()) == unwrap(this)
}



















fun measuredCancellation(e: Throwable, ctx: CoroutineContext) = e.isCancellationCause(ctx)
