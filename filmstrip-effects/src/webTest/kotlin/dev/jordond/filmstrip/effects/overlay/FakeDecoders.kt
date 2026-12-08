@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsArray

internal external interface FakeFrame : DecodedFrame {
  val copies: Int
  val closed: Int
}

internal external interface FakeHevcDecoder : HevcDecoder {
  val frames: JsArray<FakeFrame>
}

internal external interface FakeImageDecoder : ImageDecoder {
  val frames: JsArray<FakeFrame>
}

internal fun fakeHevcDecoder(
  init: VideoDecoderInit,
  first: Int,
  rest: Int,
  stall: Boolean,
): FakeHevcDecoder =
  js(
    """({
      frames: [],
      stamps: [],
      configure() {},
      decode(chunk) { this.stamps.push(chunk.timestamp); },
      close() {},
      flush() {
        for (const stamp of this.stamps) {
          const side = stamp === 0 ? first : rest;
          const frame = {
            codedWidth: side, codedHeight: side, displayWidth: side, displayHeight: side,
            visibleRect: { x: 0, y: 0, width: side, height: side },
            format: 'I420', colorSpace: {}, timestamp: stamp, copies: 0, closed: 0,
            allocationSize() { return 16; },
            copyTo() { this.copies++; return stall ? new Promise(() => {}) : Promise.resolve([]); },
            close() { this.closed++; },
          };
          this.frames.push(frame);
          init.output(frame);
        }
        return Promise.resolve();
      },
    })""",
  )

internal fun decliningHevcDecoder(init: VideoDecoderInit): FakeHevcDecoder =
  js(
    """({
      frames: [],
      closed: false,
      configure() {
        this.closed = true;
        init.error(new DOMException('Unsupported configuration.', 'OperationError'));
      },
      decode() {
        if (this.closed) throw new DOMException('Cannot call decode on a closed codec.', 'InvalidStateError');
      },
      close() {},
      flush() { return Promise.reject(new DOMException('Unsupported configuration.', 'OperationError')); },
    })""",
  )

internal fun fakeImageDecoder(side: Int): FakeImageDecoder =
  js(
    """({
      frames: [],
      close() {},
      decode() {
        const frame = {
          codedWidth: side, codedHeight: side, displayWidth: side, displayHeight: side,
          visibleRect: { x: 0, y: 0, width: side, height: side },
          format: 'I420', colorSpace: {}, timestamp: 0, copies: 0, closed: 0,
          allocationSize() { return 16; },
          copyTo() { this.copies++; return Promise.resolve([]); },
          close() { this.closed++; },
        };
        this.frames.push(frame);
        return Promise.resolve({ image: frame });
      },
    })""",
  )

internal fun JsArray<FakeFrame>.all(): List<FakeFrame> = List(length) { this[it]!! }
