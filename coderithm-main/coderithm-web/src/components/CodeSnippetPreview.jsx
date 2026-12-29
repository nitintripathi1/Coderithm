import { FileCode2, GitCommit, X } from 'lucide-react';

export default function CodeSnippetPreview({ snippet, loading, error, onClose }) {
  if (!snippet && !loading && !error) {
    return null;
  }

  const lines = snippet?.content ? snippet.content.split('\n') : [];
  const startLine = snippet?.startLine ?? 1;

  return (
    <div className="rounded-xl border border-cyan-500/30 bg-slate-900/95 shadow-2xl overflow-hidden">
      <div className="flex items-center justify-between px-4 py-3 border-b border-slate-800 bg-slate-900">
        <div className="flex items-center gap-2.5 min-w-0">
          <FileCode2 className="h-4 w-4 text-cyan-400 shrink-0" />
          <span className="font-mono text-xs font-semibold text-cyan-200 truncate">
            {snippet?.filePath || 'Loading source snippet...'}
          </span>
          {snippet && (
            <span className="text-[11px] px-2 py-0.5 rounded bg-slate-800 text-slate-300 font-mono shrink-0">
              L{snippet.startLine}–{snippet.endLine}
            </span>
          )}
          {snippet?.language && (
            <span className="text-[11px] px-2 py-0.5 rounded bg-cyan-500/10 text-cyan-300 border border-cyan-500/20 shrink-0">
              {snippet.language}
            </span>
          )}
        </div>

        <div className="flex items-center gap-3">
          {snippet?.commitSha && (
            <span className="hidden sm:inline-flex items-center gap-1 text-[11px] text-slate-400 font-mono">
              <GitCommit className="h-3.5 w-3.5" />
              {snippet.commitSha.slice(0, 7)}
            </span>
          )}
          {onClose && (
            <button
              type="button"
              onClick={onClose}
              className="p-1 rounded-md text-slate-400 hover:text-white hover:bg-slate-800"
              aria-label="Close snippet preview"
            >
              <X className="h-4 w-4" />
            </button>
          )}
        </div>
      </div>

      {loading && (
        <div className="p-4 text-xs text-slate-400 animate-pulse">Loading source snippet...</div>
      )}

      {error && (
        <div className="p-4 text-xs text-rose-300 bg-rose-500/10">{error}</div>
      )}

      {snippet && !loading && (
        <div className="max-h-80 overflow-auto bg-slate-950 p-3 font-mono text-xs leading-5">
          {lines.map((line, idx) => (
            <div key={idx} className="flex gap-3 hover:bg-slate-900/70 px-1 rounded">
              <span className="w-10 text-right text-slate-600 select-none shrink-0">
                {startLine + idx}
              </span>
              <span className="text-slate-200 whitespace-pre">{line}</span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
