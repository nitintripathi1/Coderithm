import { useState } from 'react';
import { CheckCircle2, ExternalLink, ShieldAlert, XCircle } from 'lucide-react';

export default function ActionConfirmationCard({ action, onConfirm, onReject, busyId }) {
  const [rejectReason, setRejectReason] = useState('');
  const [showRejectBox, setShowRejectBox] = useState(false);

  const isPending = action.status === 'PENDING';
  const isBusy = busyId === action.id;

  const badgeClass =
    action.status === 'EXECUTED'
      ? 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30'
      : action.status === 'REJECTED'
      ? 'bg-slate-700/60 text-slate-300 border-slate-600'
      : action.status === 'FAILED'
      ? 'bg-rose-500/15 text-rose-300 border-rose-500/30'
      : 'bg-amber-500/15 text-amber-300 border-amber-500/30';

  const issueUrl = action.result?.url || action.result?.htmlUrl || action.result?.html_url;

  return (
    <div className="rounded-xl border border-amber-500/30 bg-slate-900/90 p-4 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <ShieldAlert className="h-4 w-4 text-amber-400" />
          <span className="text-sm font-semibold text-white">
            Human-in-the-Loop Action: <code className="text-amber-300">{action.toolName}</code>
          </span>
        </div>
        <span className={`text-xs font-semibold px-2.5 py-0.5 rounded-full border ${badgeClass}`}>
          {action.status}
        </span>
      </div>

      {action.reason && <p className="text-xs text-slate-300">{action.reason}</p>}

      <div className="bg-slate-950 border border-slate-800 rounded-lg p-3 overflow-x-auto">
        <div className="text-[11px] uppercase tracking-wider text-slate-500 mb-1.5 font-semibold">
          Proposed Arguments
        </div>
        <pre className="text-xs text-cyan-200 font-mono whitespace-pre-wrap">
          {JSON.stringify(action.arguments || {}, null, 2)}
        </pre>
      </div>

      {action.status === 'EXECUTED' && action.result && (
        <div className="bg-emerald-500/10 border border-emerald-500/25 rounded-lg p-3 text-xs text-emerald-200 space-y-1">
          <div className="flex items-center justify-between gap-2 font-semibold">
            <span className="flex items-center gap-1.5">
              <CheckCircle2 className="h-4 w-4 text-emerald-400" />
              Action Executed Successfully
            </span>
            {issueUrl && (
              <a
                href={issueUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1 text-cyan-300 hover:underline"
              >
                View on GitHub <ExternalLink className="h-3.5 w-3.5" />
              </a>
            )}
          </div>
          <pre className="font-mono text-[11px] text-emerald-100/90 whitespace-pre-wrap">
            {JSON.stringify(action.result, null, 2)}
          </pre>
        </div>
      )}

      {action.errorMessage && (
        <div className="text-xs text-rose-300 bg-rose-500/10 border border-rose-500/30 rounded-lg p-2.5">
          {action.errorMessage}
        </div>
      )}

      {isPending && (
        <div className="space-y-2 pt-1">
          {showRejectBox && (
            <input
              type="text"
              value={rejectReason}
              onChange={(e) => setRejectReason(e.target.value)}
              placeholder="Optional reason for rejecting this action..."
              className="w-full rounded-lg bg-slate-950 border border-slate-700 px-3 py-2 text-xs text-slate-100 focus:outline-none focus:border-cyan-500"
            />
          )}

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={isBusy}
              onClick={() => onConfirm(action.id)}
              className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 text-slate-950 font-semibold text-xs transition-colors"
            >
              <CheckCircle2 className="h-4 w-4" />
              {isBusy ? 'Executing...' : 'Confirm & Execute'}
            </button>

            {!showRejectBox ? (
              <button
                type="button"
                disabled={isBusy}
                onClick={() => setShowRejectBox(true)}
                className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-slate-800 hover:bg-rose-500/20 hover:text-rose-300 border border-slate-700 text-slate-200 font-semibold text-xs transition-colors"
              >
                <XCircle className="h-4 w-4" />
                Reject
              </button>
            ) : (
              <>
                <button
                  type="button"
                  disabled={isBusy}
                  onClick={() => onReject(action.id, rejectReason)}
                  className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-rose-500 hover:bg-rose-400 disabled:opacity-50 text-white font-semibold text-xs transition-colors"
                >
                  Confirm Rejection
                </button>
                <button
                  type="button"
                  onClick={() => setShowRejectBox(false)}
                  className="px-3 py-2 rounded-lg text-xs text-slate-400 hover:text-slate-200"
                >
                  Cancel
                </button>
              </>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
