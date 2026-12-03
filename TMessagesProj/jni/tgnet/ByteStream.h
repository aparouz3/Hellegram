/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#ifndef BYTESTREAM_H
#define BYTESTREAM_H

#include <vector>
#include <stdint.h>
#include <pthread.h>

class NativeByteBuffer;

class ByteStream {

public:
    ByteStream();
    ~ByteStream();
    void append(NativeByteBuffer *buffer);
    bool hasData();
    void get(NativeByteBuffer *dst);
    void discard(uint32_t count);
    void clean();

private:
    std::vector<NativeByteBuffer *> buffersQueue;
    // Guards `buffersQueue`. The network thread iterates it in get()/discard()
    // from ConnectionSocket::onEvent(), while Connection::sendData() ->
    // writeBuffer() -> append()/hasData() can run off that thread. The unsync
    // push_back reallocation let get() read freed or half-updated storage and
    // dereference a null NativeByteBuffer* -> SIGSEGV in
    // NativeByteBuffer::remaining() (fault addr 0xc == offsetof(_limit)).
    // Every method takes the lock for its own body only and none of them call
    // another ByteStream method, so a plain (non-recursive) mutex cannot
    // self-deadlock here.
    pthread_mutex_t buffersQueueMutex;
};

#endif
