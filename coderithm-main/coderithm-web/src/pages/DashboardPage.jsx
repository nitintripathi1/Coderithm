import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  Activity,
  ArrowRight,
  Bot,
  CheckCircle2,
  FolderGit2,
  ShieldAlert,
  Wrench,
} from 'lucide-react';
import { agentApi, healthApi, repoApi } from '../api/endpoints';
import { formatApiError } from '../api/client';
import ActionConfirmationCard from '../components/ActionConfirmationCard';

export default function DashboardPage() {
  const [repos, setRepos] = useState([]);
  const [actions, setActions] = useState([]);
  const [tools, setTools] = useState([]);
  const [auditLogs, setAuditLogs] = useState([]);
  const [healthStatus, setHealthStatus] = useState('CHECKING');
  const [busyActionId, setBusyActionId] = useState(null);
  const [error, setError] = useState('');

  const loadDashboard = async () => {
    setError('');
    try {
      const [repoList, actionList, logList] = await Promise.all([
        repoApi.list(),
        agentApi.listActions(),
        agentApi.listAuditLogs(),
      ]);
      setRepos(repoList);
      setActions(actionList);
      setAuditLogs(logList.slice(0, 8));
    } catch (err) {
      setError(formatApiError(err, 'Failed to load dashboard summary'));
    }

    try {
      const h = await healthApi.check();
      setHealthStatus(h?.status || 'UP');
    } catch {
      setHealthStatus('DEGRADED');
    }

    try {
      const discovered = await agentApi.listTools();
      setTools(discovered);
    } catch {
      setTools([]);
    }
  };

  useEffect(() => {
    loadDashboard();
  }, []);

  const handleConfirm = async (actionId) => {
    setBusyActionId(actionId);
    setError('');
    try {
      const updated = await agentApi.confirmAction(actionId);
      setActions((prev) => prev.map((a) => (a.id === actionId ? updated : a)));
      const logs = await agentApi.listAuditLogs();
      setAuditLogs(logs.slice(0, 8));
    } catch (err) {
      setError(formatApiError(err, 'Failed to confirm action'));
    } finally {
      setBusyActionId(null);
    }
  };

  const handleReject = async (actionId, reason) => {
    setBusyActionId(actionId);
    setError('');
    try {
      const updated = await agentApi.rejectAction(actionId, reason);
      setActions((prev) => prev.map((a) => (a.id === actionId ? updated : a)));
      const logs = await agentApi.listAuditLogs();
      setAuditLogs(logs.slice(0, 8));
    } catch (err) {
      setError(formatApiError(err, 'Failed to reject action'));
    } finally {
      setBusyActionId(null);
    }
  };

  const readyRepos = repos.filter((r) => r.status === 'READY').length;
  const pendingActions = actions.filter((a) => a.status === 'PENDING');

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-white">Engineering Overview</h1>
          <p className="text-sm text-slate-400">
            Coderithm — Understand Your Code. Engineer Smarter.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Link
            to="/repos"
            className="inline-flex items-center gap-2 px-4 py-2 rounded-xl bg-slate-800 hover:bg-slate-700 text-xs font-semibold text-white transition-colors"
          >
            <FolderGit2 className="h-4 w-4 text-cyan-400" />
            Manage Repositories
          </Link>
          <Link
            to="/chat"
            className="inline-flex items-center gap-2 px-4 py-2 rounded-xl bg-cyan-500 hover:bg-cyan-400 text-xs font-semibold text-slate-950 transition-colors"
          >
            <Bot className="h-4 w-4" />
            Open AI Workspace
          </Link>
        </div>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-xs text-rose-200">
          {error}
        </div>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-4">
          <div className="text-xs text-slate-400 flex items-center justify-between">
            <span>Connected Repos</span>
            <FolderGit2 className="h-4 w-4 text-cyan-400" />
          </div>
          <div className="mt-2 text-2xl font-bold text-white">{repos.length}</div>
          <div className="text-[11px] text-slate-500 mt-1">{readyRepos} ready for RAG</div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-4">
          <div className="text-xs text-slate-400 flex items-center justify-between">
            <span>Pending Approvals</span>
            <ShieldAlert className="h-4 w-4 text-amber-400" />
          </div>
          <div className="mt-2 text-2xl font-bold text-white">{pendingActions.length}</div>
          <div className="text-[11px] text-slate-500 mt-1">Human-in-the-Loop write queue</div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-4">
          <div className="text-xs text-slate-400 flex items-center justify-between">
            <span>MCP Tools Discovered</span>
            <Wrench className="h-4 w-4 text-violet-400" />
          </div>
          <div className="mt-2 text-2xl font-bold text-white">{tools.length}</div>
          <div className="text-[11px] text-slate-500 mt-1">
            {tools.map((t) => t.name).join(', ') || 'Connect MCP server on :8081'}
          </div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-4">
          <div className="text-xs text-slate-400 flex items-center justify-between">
            <span>Platform Health</span>
            <Activity className="h-4 w-4 text-emerald-400" />
          </div>
          <div className="mt-2 text-2xl font-bold text-emerald-400">{healthStatus}</div>
          <div className="text-[11px] text-slate-500 mt-1">PostgreSQL + pgvector + Redis</div>
        </div>
      </div>

      {pendingActions.length > 0 && (
        <section className="space-y-3">
          <h2 className="text-base font-semibold text-white">Pending Human-in-the-Loop Actions</h2>
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
            {pendingActions.map((action) => (
              <ActionConfirmationCard
                key={action.id}
                action={action}
                onConfirm={handleConfirm}
                onReject={handleReject}
                busyId={busyActionId}
              />
            ))}
          </div>
        </section>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-4">
          <div className="flex items-center justify-between">
            <h2 className="text-base font-semibold text-white">Recent Repositories</h2>
            <Link to="/repos" className="text-xs text-cyan-400 hover:underline inline-flex items-center gap-1">
              View all <ArrowRight className="h-3.5 w-3.5" />
            </Link>
          </div>
          {repos.length === 0 ? (
            <p className="text-xs text-slate-500">
              No repositories registered yet. Connect a public GitHub URL to begin indexing.
            </p>
          ) : (
            <div className="space-y-2.5">
              {repos.slice(0, 5).map((repo) => (
                <div
                  key={repo.id}
                  className="flex items-center justify-between gap-3 rounded-lg bg-slate-950 border border-slate-800 px-3.5 py-2.5"
                >
                  <div className="min-w-0">
                    <div className="text-sm font-medium text-white truncate">{repo.name}</div>
                    <div className="text-[11px] text-slate-400 font-mono truncate">{repo.githubUrl}</div>
                  </div>
                  <div className="flex items-center gap-2 shrink-0">
                    <span
                      className={`text-[11px] px-2 py-0.5 rounded-full font-semibold ${
                        repo.status === 'READY'
                          ? 'bg-emerald-500/15 text-emerald-300'
                          : repo.status === 'FAILED'
                          ? 'bg-rose-500/15 text-rose-300'
                          : 'bg-cyan-500/15 text-cyan-300'
                      }`}
                    >
                      {repo.status}
                    </span>
                    <Link
                      to={`/repos/${repo.id}/indexing`}
                      className="text-xs text-cyan-400 hover:underline"
                    >
                      Index
                    </Link>
                    <Link
                      to={`/repos/${repo.id}/chat`}
                      className="text-xs text-emerald-400 hover:underline"
                    >
                      Chat
                    </Link>
                  </div>
                </div>
              ))}
            </div>
          )}
        </section>

        <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-4">
          <h2 className="text-base font-semibold text-white">Recent MCP Tool Audit Logs</h2>
          {auditLogs.length === 0 ? (
            <p className="text-xs text-slate-500">
              No MCP tool invocations recorded yet. Ask the Agent to inspect PRs, stats, or create an issue.
            </p>
          ) : (
            <div className="space-y-2">
              {auditLogs.map((log) => (
                <div
                  key={log.id}
                  className="rounded-lg bg-slate-950 border border-slate-800 px-3.5 py-2.5 text-xs flex items-center justify-between gap-3"
                >
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <CheckCircle2 className="h-3.5 w-3.5 text-cyan-400 shrink-0" />
                      <span className="font-mono font-semibold text-white">{log.toolName}</span>
                      <span className="text-[11px] text-slate-400">({log.actionType})</span>
                    </div>
                    <p className="text-[11px] text-slate-400 truncate mt-0.5">
                      {log.resultSummary || log.errorMessage || 'Recorded'}
                    </p>
                  </div>
                  <span className="text-[11px] font-mono text-slate-400 shrink-0">
                    {log.outcome} • {log.durationMs}ms
                  </span>
                </div>
              ))}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
