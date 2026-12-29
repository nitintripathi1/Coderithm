import { Bug, Clock, Cpu, Database, Layers, Zap } from 'lucide-react';

export default function DeveloperDebugPanel({ debugState, onSelectChunk }) {
  const chunks = debugState?.retrievedChunks || [];
  const metrics = debugState?.metrics;

  return (
    <aside className="rounded-xl border border-slate-800 bg-slate-900/70 p-4 space-y-4">
      <div className="flex items-center justify-between border-b border-slate-800 pb-3">
        <div className="flex items-center gap-2">
          <Bug className="h-4 w-4 text-cyan-400" />
          <h3 className="text-sm font-semibold text-white">Developer Debug Panel</h3>
        </div>
        {metrics?.retrievalStrategy && (
          <span className="text-[11px] font-mono px-2 py-0.5 rounded bg-cyan-500/10 text-cyan-300 border border-cyan-500/20">
            {metrics.retrievalStrategy}
          </span>
        )}
      </div>

      <div className="grid grid-cols-2 gap-2.5 text-xs">
        <div className="rounded-lg bg-slate-950/90 border border-slate-800 p-2.5">
          <div className="text-slate-400 flex items-center gap-1.5 mb-1">
            <Layers className="h-3.5 w-3.5 text-cyan-400" /> Strategy
          </div>
          <div className="font-mono font-semibold text-slate-100 truncate">
            {metrics?.retrievalStrategy || 'N/A'}
          </div>
        </div>

        <div className="rounded-lg bg-slate-950/90 border border-slate-800 p-2.5">
          <div className="text-slate-400 flex items-center gap-1.5 mb-1">
            <Zap className="h-3.5 w-3.5 text-amber-400" /> Cache Status
          </div>
          <div>
            {metrics ? (
              <span
                className={`inline-flex px-2 py-0.5 rounded text-[11px] font-semibold ${
                  metrics.cacheHit
                    ? 'bg-emerald-500/15 text-emerald-300 border border-emerald-500/30'
                    : 'bg-slate-800 text-slate-300 border border-slate-700'
                }`}
              >
                {metrics.cacheHit ? 'CACHE HIT' : 'CACHE MISS'}
              </span>
            ) : (
              <span className="text-slate-500">—</span>
            )}
          </div>
        </div>

        <div className="rounded-lg bg-slate-950/90 border border-slate-800 p-2.5">
          <div className="text-slate-400 flex items-center gap-1.5 mb-1">
            <Clock className="h-3.5 w-3.5 text-emerald-400" /> Response Latency
          </div>
          <div className="font-mono font-semibold text-slate-100">
            {metrics?.latencyMs != null
              ? `${metrics.latencyMs} ms`
              : debugState?.clientLatencyMs != null
              ? `${debugState.clientLatencyMs} ms`
              : '—'}
          </div>
        </div>

        <div className="rounded-lg bg-slate-950/90 border border-slate-800 p-2.5">
          <div className="text-slate-400 flex items-center gap-1.5 mb-1">
            <Cpu className="h-3.5 w-3.5 text-violet-400" /> Token Usage
          </div>
          <div className="font-mono font-semibold text-slate-100">
            {metrics?.totalTokens != null
              ? `${metrics.totalTokens} (${metrics.promptTokens ?? 0}p / ${metrics.completionTokens ?? 0}c)`
              : '—'}
          </div>
        </div>
      </div>

      <div className="space-y-2">
        <div className="flex items-center justify-between text-xs text-slate-400">
          <span className="flex items-center gap-1.5 font-medium">
            <Database className="h-3.5 w-3.5 text-cyan-400" />
            Retrieved Chunks ({chunks.length})
          </span>
          <span className="text-[11px] text-slate-500">Click chunk to preview</span>
        </div>

        {chunks.length === 0 ? (
          <div className="rounded-lg border border-dashed border-slate-800 p-4 text-xs text-slate-500 text-center">
            {metrics?.cacheHit
              ? 'Served directly from Redis exact question cache (retrieval bypassed).'
              : 'Ask a question to inspect RRF, vector similarity, and keyword scores.'}
          </div>
        ) : (
          <div className="space-y-2 max-h-[28rem] overflow-y-auto pr-1">
            {chunks.map((chunk, index) => (
              <button
                key={chunk.chunkId || index}
                type="button"
                onClick={() => onSelectChunk?.(chunk)}
                className="w-full text-left rounded-lg border border-slate-800 hover:border-cyan-500/40 bg-slate-950/80 p-3 transition-colors space-y-2"
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="font-mono text-[11px] text-cyan-300 truncate">
                    #{index + 1} {chunk.filePath}:{chunk.startLine}-{chunk.endLine}
                  </span>
                  <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-slate-800 text-slate-300 shrink-0">
                    RRF {typeof chunk.rrfScore === 'number' ? chunk.rrfScore.toFixed(4) : '0.0000'}
                  </span>
                </div>

                <div className="flex flex-wrap gap-1.5 text-[10px] font-mono text-slate-400">
                  <span className="px-1.5 py-0.5 rounded bg-slate-900 border border-slate-800">
                    vecRank: {chunk.vectorRank ?? '—'}
                  </span>
                  <span className="px-1.5 py-0.5 rounded bg-slate-900 border border-slate-800">
                    vecSim: {chunk.vectorSimilarity != null ? chunk.vectorSimilarity.toFixed(3) : '—'}
                  </span>
                  <span className="px-1.5 py-0.5 rounded bg-slate-900 border border-slate-800">
                    kwRank: {chunk.keywordRank ?? '—'}
                  </span>
                  <span className="px-1.5 py-0.5 rounded bg-slate-900 border border-slate-800">
                    kwScore: {chunk.keywordScore != null ? chunk.keywordScore.toFixed(3) : '—'}
                  </span>
                </div>

                {chunk.content && (
                  <pre className="text-[11px] text-slate-400 line-clamp-2 whitespace-pre-wrap font-mono">
                    {chunk.content}
                  </pre>
                )}
              </button>
            ))}
          </div>
        )}
      </div>
    </aside>
  );
}
