package com.autodroid.assistant.exec

import android.os.RemoteException
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * `type_text` 的执行侧。工具输入只有编号和文本，不接 resource-id、bounds、焦点或输入法。
 * 进程内无状态，不持 Context、shell、任务状态；只在持有观察的同一调度器上调用。
 */
class TypeTextExecutor(
    private val session: TextInputSession,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {

    /**
     * 写入文字。编号先核对代次，再检查可编辑和 bounds，最后进主线程段找唯一节点并写入。
     * 只返回执行器错误，不映射停止原因（`exec` 不 import `task`）。
     */
    suspend fun typeText(
        store: ObservationStore,
        nodeId: Int,
        text: String,
        expectedObservationId: Long,
    ): ExecResult<Unit> {
        // 代次检查先于解析：新观察里即使有同号节点，旧代次的调用也不能用。
        if (store.currentObservationId() != expectedObservationId) {
            return ExecResult.Failure(ExecError.NodeIdExpired)
        }
        val observed = store.node(nodeId) ?: return ExecResult.Failure(ExecError.NodeIdExpired)
        if (!observed.editable) return ExecResult.Failure(ExecError.TargetNotEditable)
        // 判据与 PR6 的 EmptyBounds 一致：宽或高不大于 0。
        if (observed.bounds.isEmpty) return ExecResult.Failure(ExecError.EmptyBounds)

        return withContext(mainDispatcher) {
            ensureActive()
            try {
                write(observed, text)
            } catch (e: CancellationException) {
                // 取消原样抛出，不变成通道不可用。
                throw e
            } catch (e: RemoteException) {
                ExecResult.Failure(ExecError.InputChannelUnavailable)
            } catch (e: IllegalStateException) {
                ExecResult.Failure(ExecError.InputChannelUnavailable)
            } catch (e: SecurityException) {
                ExecResult.Failure(ExecError.InputChannelUnavailable)
            }
        }
    }

    /**
     * 主线程段：连接检查、前序遍历、唯一映射、写入、刷新、读回。
     * 只读活动窗口的当前树一次，不调用 getWindows、不生成观察、不重试。
     */
    private fun write(observed: ScreenNode, text: String): ExecResult<Unit> {
        if (!session.isConnected()) return ExecResult.Failure(ExecError.InputChannelUnavailable)
        val root = session.root() ?: return ExecResult.Failure(ExecError.InputChannelUnavailable)
        val candidates = ArrayList<TextInputNode>()
        collect(root, candidates)
        val target = when (val resolution = resolveTextTarget(observed, candidates)) {
            is TextTargetResolution.Found -> candidates[resolution.index]
            TextTargetResolution.NotFound -> return ExecResult.Failure(ExecError.InputChannelUnavailable)
            TextTargetResolution.Ambiguous -> return ExecResult.Failure(ExecError.InputChannelUnavailable)
        }
        // 动作被接受只说明请求送达；文本是否落地靠 refresh 后的读回。
        if (!target.setText(text)) return ExecResult.Failure(ExecError.InputChannelUnavailable)
        // 刷新失败说明节点可能已被页面替换，无法证明写的是原来那个框。
        if (!target.refresh()) return ExecResult.Failure(ExecError.InputChannelUnavailable)
        return if (target.text.orEmpty() == text) {
            ExecResult.Success(Unit)
        } else {
            ExecResult.Failure(ExecError.TextWriteMismatch)
        }
    }

    /** 前序遍历，不可编辑节点也收集，过滤只在映射里做。 */
    private fun collect(node: TextInputNode, into: MutableList<TextInputNode>) {
        into += node
        for (child in node.children) collect(child, into)
    }
}
