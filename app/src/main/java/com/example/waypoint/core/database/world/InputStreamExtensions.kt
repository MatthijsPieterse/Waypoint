package com.example.waypoint.core.database.world

import java.io.InputStream

/** API-29-compatible exact header read; Java 11 readNBytes is only exposed by Android 33. */
fun InputStream.readHeader(size: Int): ByteArray {
    val result=ByteArray(size); var offset=0
    while(offset<size) { val count=read(result,offset,size-offset); if(count<0) return result.copyOf(offset); offset+=count }
    return result
}
