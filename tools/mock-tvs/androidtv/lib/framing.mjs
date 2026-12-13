// Android TV Remote v2 stream framing, the same on both ports: each protobuf message is preceded by
// its length as a protobuf varint ("writeDelimitedTo"). A TCP read may hold part of a frame, several
// frames, or a split anywhere, including inside the length varint.
import { encodeVarint } from './protobuf.mjs';

/** Largest frame payload accepted by default. Voice chunks (20 KiB of samples) are the largest messages. */
export const DEFAULT_MAX_FRAME = 65536;
/** A length varint longer than this cannot describe a frame this protocol uses. */
export const MAX_LENGTH_VARINT_BYTES = 5;

export class FrameError extends Error {
  constructor(code, message) {
    super(`${code}: ${message}`);
    this.code = code;
  }
}

/** Prefixes a payload with its varint length. */
export function frame(payload) {
  return Buffer.concat([encodeVarint(payload.length), payload]);
}

/**
 * Splits a byte stream into frame payloads.
 * push() returns the complete payloads found so far and keeps the rest buffered. It throws a
 * FrameError when the stream cannot be valid; the caller must then close the connection, because
 * a length-delimited stream cannot be resynchronised.
 */
export class FrameDecoder {
  constructor({ maxFrameSize = DEFAULT_MAX_FRAME } = {}) {
    this.maxFrameSize = maxFrameSize;
    this.buffer = Buffer.alloc(0);
  }

  get bufferedBytes() {
    return this.buffer.length;
  }

  push(chunk) {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : Buffer.from(chunk);
    const frames = [];
    for (;;) {
      const header = this.#readLength();
      if (!header) break;
      const total = header.headerLength + header.length;
      if (this.buffer.length < total) break;
      frames.push(Buffer.from(this.buffer.subarray(header.headerLength, total)));
      this.buffer = this.buffer.subarray(total);
    }
    return frames;
  }

  #readLength() {
    let value = 0;
    for (let i = 0; i < MAX_LENGTH_VARINT_BYTES; i++) {
      if (i >= this.buffer.length) return null; // need more bytes
      const byte = this.buffer[i];
      value += (byte & 0x7f) * 2 ** (7 * i);
      if ((byte & 0x80) === 0) {
        if (value > this.maxFrameSize) {
          throw new FrameError('frame_too_large', `frame of ${value} bytes exceeds the limit of ${this.maxFrameSize}`);
        }
        return { length: value, headerLength: i + 1 };
      }
      // Reject as soon as the declared size is certain to exceed the limit.
      if (value > this.maxFrameSize) {
        throw new FrameError('frame_too_large', `frame length exceeds the limit of ${this.maxFrameSize}`);
      }
    }
    throw new FrameError('length_varint_too_long', `length varint longer than ${MAX_LENGTH_VARINT_BYTES} bytes`);
  }
}
