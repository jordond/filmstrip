package dev.jordond.filmstrip.internal

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.memcpy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal class HttpReply(
  val status: Int,
  val etag: String?,
  val contentLength: Long,
)

internal class HttpFailure(
  override val message: String,
) : Exception(message)

internal class HttpRequest(
  val url: NSURL,
  val method: String = "GET",
  val firstBytes: Int? = null,
  val idle: Duration,
  val total: Duration,
  val limit: Long,
  val admit: (Long) -> Throwable? = { null },
) {
  val readsWhole: Boolean get() = method == "GET" && firstBytes == null
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal suspend fun httpRequest(
  request: HttpRequest,
  onBytes: (ByteArray) -> Boolean = { true },
): HttpReply {
  val done = CompletableDeferred<Result<HttpReply>>()
  val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration
  configuration.timeoutIntervalForRequest = request.idle.inWholeMilliseconds / MILLIS
  configuration.timeoutIntervalForResource = request.total.inWholeMilliseconds / MILLIS
  val queue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
  val receiver =
    Receiver(request, onBytes) { reply, failure ->
      done.complete(if (failure == null) Result.success(reply!!) else Result.failure(failure))
    }
  val session = NSURLSession.sessionWithConfiguration(configuration, receiver, queue)
  val message = NSMutableURLRequest.requestWithURL(request.url)
  message.setHTTPMethod(request.method)
  message.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
  request.firstBytes?.let { message.setValue("bytes=0-${it - 1}", forHTTPHeaderField = "Range") }
  val task = session.dataTaskWithRequest(message)
  task.resume()
  session.finishTasksAndInvalidate()
  return try {
    done.await().getOrThrow()
  } catch (cancelled: CancellationException) {
    task.cancel()
    session.invalidateAndCancel()
    withContext(NonCancellable) { withTimeoutOrNull(CANCEL_GRACE) { done.await() } }
    throw cancelled
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class Receiver(
  private val request: HttpRequest,
  private val onBytes: (ByteArray) -> Boolean,
  private val finish: (HttpReply?, Throwable?) -> Unit,
) : NSObject(),
  NSURLSessionDataDelegateProtocol {
  private var reply: HttpReply? = null
  private var received = 0L
  private var refused: Throwable? = null
  private var stopped = false
  private val started = TimeSource.Monotonic.markNow()

  override fun URLSession(
    session: NSURLSession,
    dataTask: NSURLSessionDataTask,
    didReceiveResponse: NSURLResponse,
    completionHandler: (NSURLSessionResponseDisposition) -> Unit,
  ) {
    val http = didReceiveResponse as? NSHTTPURLResponse
    val length = didReceiveResponse.expectedContentLength
    val status = http?.statusCode?.toInt() ?: 0
    val etag = http?.allHeaderFields?.get("Etag") as? String ?: http?.allHeaderFields?.get("ETag") as? String
    reply = HttpReply(status, etag, length)
    val unfit = if (request.readsWhole && length >= 0) request.admit(length) else null
    if (request.readsWhole && length > request.limit) {
      refused = HttpFailure("The server says the file is $length bytes, past the ${request.limit} byte limit.")
      completionHandler(NSURLSessionResponseCancel)
    } else if (unfit != null) {
      refused = unfit
      completionHandler(NSURLSessionResponseCancel)
    } else {
      completionHandler(NSURLSessionResponseAllow)
    }
  }

  override fun URLSession(
    session: NSURLSession,
    dataTask: NSURLSessionDataTask,
    didReceiveData: NSData,
  ) {
    if (refused != null || stopped) return
    val length = didReceiveData.length.toInt()
    received += length
    val declared = reply?.contentLength?.takeIf { it >= 0 && request.readsWhole }
    val bound = declared ?: request.limit
    if (request.readsWhole && received > bound) {
      refused =
        if (declared != null) {
          HttpFailure("The server sent more than the $declared bytes its Content-Length promised.")
        } else {
          HttpFailure("The server sent more than the ${request.limit} byte limit and did not stop.")
        }
      dataTask.cancel()
      return
    }
    val bytes = ByteArray(length)
    if (length > 0) bytes.usePinned { memcpy(it.addressOf(0), didReceiveData.bytes, length.convert()) }
    try {
      if (!onBytes(bytes)) {
        stopped = true
        dataTask.cancel()
      }
    } catch (failure: Throwable) {
      refused = failure
      dataTask.cancel()
    }
  }

  override fun URLSession(
    session: NSURLSession,
    task: NSURLSessionTask,
    didCompleteWithError: NSError?,
  ) {
    val failure =
      when {
        refused != null -> refused
        stopped -> null
        didCompleteWithError != null -> HttpFailure(describe(didCompleteWithError))
        else -> null
      }
    finish(reply, failure)
  }

  private fun describe(error: NSError): String =
    if (error.code == TIMED_OUT) {
      if (started.elapsedNow() + TIMER_SLACK >= request.total) {
        "The download took longer than the ${request.total} it is allowed."
      } else {
        "The server sent nothing for ${request.idle}."
      }
    } else {
      error.localizedDescription
    }
}

private const val MILLIS = 1000.0
private val CANCEL_GRACE = 10.seconds
private val TIMER_SLACK = 250.milliseconds
private const val TIMED_OUT = -1001L
