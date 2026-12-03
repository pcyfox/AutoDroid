package com.autodroid.assistant.task

/** 一次任务请求。第一档只有本地说法这一条路径，句子不会被上传。 */
data class TaskRequest(val phrase: String)
