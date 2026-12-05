/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include "ByteStream.h"
#include "NativeByteBuffer.h"

ByteStream::ByteStream() {
    pthread_mutex_init(&buffersQueueMutex, nullptr);
}

ByteStream::~ByteStream() {
    pthread_mutex_destroy(&buffersQueueMutex);
}

void ByteStream::append(NativeByteBuffer *buffer) {
    if (buffer == nullptr) {
        return;
    }
    pthread_mutex_lock(&buffersQueueMutex);
    buffersQueue.push_back(buffer);
    pthread_mutex_unlock(&buffersQueueMutex);
}

bool ByteStream::hasData() {
    pthread_mutex_lock(&buffersQueueMutex);
    size_t size = buffersQueue.size();
    bool result = false;
    for (uint32_t a = 0; a < size; a++) {
        NativeByteBuffer *buffer = buffersQueue[a];
        if (buffer != nullptr && buffer->hasRemaining()) {
            result = true;
            break;
        }
    }
    pthread_mutex_unlock(&buffersQueueMutex);
    return result;
}

void ByteStream::get(NativeByteBuffer *dst) {
    if (dst == nullptr) {
        return;
    }

    pthread_mutex_lock(&buffersQueueMutex);
    size_t size = buffersQueue.size();
    for (uint32_t a = 0; a < size; a++) {
        NativeByteBuffer *buffer = buffersQueue[a];
        if (buffer == nullptr) {
            continue;
        }
        if (buffer->remaining() > dst->remaining()) {
            dst->writeBytes(buffer->bytes(), buffer->position(), dst->remaining());
            break;
        }
        dst->writeBytes(buffer->bytes(), buffer->position(), buffer->remaining());
        if (!dst->hasRemaining()) {
            break;
        }
    }
    pthread_mutex_unlock(&buffersQueueMutex);
}

void ByteStream::discard(uint32_t count) {
    pthread_mutex_lock(&buffersQueueMutex);
    uint32_t remaining;
    NativeByteBuffer *buffer;
    while (count > 0) {
        if (buffersQueue.empty()) {
            break;
        }
        buffer = buffersQueue[0];
        if (buffer == nullptr) {
            buffersQueue.erase(buffersQueue.begin());
            continue;
        }
        remaining = buffer->remaining();
        if (count < remaining) {
            buffer->position(buffer->position() + count);
            break;
        }
        buffer->reuse();
        buffersQueue.erase(buffersQueue.begin());
        count -= remaining;
    }
    pthread_mutex_unlock(&buffersQueueMutex);
}

void ByteStream::clean() {
    pthread_mutex_lock(&buffersQueueMutex);
    if (buffersQueue.empty()) {
        pthread_mutex_unlock(&buffersQueueMutex);
        return;
    }
    size_t size = buffersQueue.size();
    for (uint32_t a = 0; a < size; a++) {
        NativeByteBuffer *buffer = buffersQueue[a];
        if (buffer != nullptr) {
            buffer->reuse();
        }
    }
    buffersQueue.clear();
    pthread_mutex_unlock(&buffersQueueMutex);
}
