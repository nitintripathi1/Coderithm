import { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import {
  AlertTriangle,
  ArrowLeft,
  Bot,
  CheckCircle2,
  GitCommit,
  Loader2,
  Play,
  RefreshCw,
} from 'lucide-react';
import { ingestionApi, repoApi } from '../api/endpoints';
import { formatApiError } from '../api/client';

export default function RepositoryIndexingPage() {
  const { id } = useParams();
  const [repo, setRepo] = useState(null);
  const [job, setJob] = useState(null);
  const [noJobYet, setNoJobYet] = useState(false);
  const [triggering, setTriggering] = useState(false);
  const [error, setError] = useState('');

  const refreshStatus = useCallback(async () => {
    try {
      const [repoData, jobData] = await Promise.all([
        repoApi.get(id),
        ingestionApi.getStatus(id).catch((err) => {
          if (err?.response?.status === 404) {
            setNoJobYet(true);
            return null;
          }
          throw err;
        }),
      ]);
      setRepo(repoData);
      if (jobData) {
        setNoJobYet(false);
        setJob(jobData);
      }
    } catch (err) {
      setError(formatApiError(err, 'Failed to fetch repository indexing status'));
    }
  }, [id]);

  useEffect(() => {
    refreshStatus();
  }, [refreshStatus]);

  useEffect(() => {
    if (!job || (job.status !== 'QUEUED' && job.status !== 'RUNNING')) {
      return undefined;
    }
    const timer = setInterval(() => {
      refreshStatus();
    }, 1500);
    return () => clearInterval(timer);
  }, [job, refreshStatus]);

  const handleStart = async (reindex) => {
    setError('');
    setTriggering(true);
    try {
      const started = reindex
        ? await ingestionApi.startReindex(id)
        : await ingestionApi.startIngest(id);
      setNoJobYet(false);
      setJob(started);
      const repoData = await repoApi.get(id);
      setRepo(repoData);
    } catch (err) {
      setError(formatApiError(err, 'Failed to start ingestion job'));
    } finally {
      setTriggering(false);
    }
  };

  const isRunning = job?.status === 'QUEUED' || job?.status === 'RUNNING';

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="space-y-1">
          <Link
            to="/repos"
            className="inline-flex items-center gap-1.5 text-xs text-slate-400 hover:text-cyan-300"
          >
            <ArrowLeft className="h-3.5 w-3.5" /> Back to Repositories
          </Link>
          <h1 className="text-2xl font-bold text-white">
            Indexing Progress {repo ? `• ${repo.name}` : ''}
          </h1>
          {repo && (
            <p className="text-xs font-mono text-slate-400">
              {repo.githubUrl} (branch: {repo.defaultBranch})
            </p>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={triggering || isRunning}
            onClick={() => handleStart(false)}
            className="inline-flex items-center gap-2 px-4 py-2 rounded-lg bg-cyan-500 hover:bg-cyan-400 disabled:opacity-50 text-slate-950 font-semibold text-xs transition-colors"
          >
            {isRunning ? <Loader2 className="h-4 w-4 animate-spin" /> : <Play className="h-4 w-4" />}
            Index Repository
          </button>
          <button
            type="button"
            disabled={triggering || isRunning}
            onClick={() => handleStart(true)}
            className="inline-flex items-center gap-2 px-4 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-50 text-white font-semibold text-xs border border-slate-700 transition-colors"
          >
            <RefreshCw className="h-4 w-4" />
            Full Re-index
          </button>
          <Link
            to={`/repos/${id}/chat`}
            className="inline-flex items-center gap-2 px-4 py-2 rounded-lg bg-emerald-500/15 hover:bg-emerald-500/25 border border-emerald-500/30 text-emerald-300 font-semibold text-xs"
          >
            <Bot className="h-4 w-4" />
            Open AI Chat
          </Link>
        </div>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-xs text-rose-200">
          {error}
        </div>
      )}

      {noJobYet && !job ? (
        <div className="rounded-xl border border-dashed border-slate-800 bg-slate-900/40 p-8 text-center space-y-3">
          <p className="text-sm text-slate-300">
            This repository has not been indexed yet.
          </p>
          <p className="text-xs text-slate-500">
            Click <strong>Index Repository</strong> to clone via JGit, scan secrets, chunk source files, and compute 768-d pgvector embeddings.
          </p>
        </div>
      ) : job ? (
        <div className="space-y-5">
          <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-5 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex items-center gap-2.5">
                {job.status === 'COMPLETED' ? (
                  <CheckCircle2 className="h-5 w-5 text-emerald-400" />
                ) : job.status === 'FAILED' ? (
                  <AlertTriangle className="h-5 w-5 text-rose-400" />
                ) : (
                  <Loader2 className="h-5 w-5 text-cyan-400 animate-spin" />
                )}
                <span className="text-base font-semibold text-white">
                  Latest Job: {job.status}
                </span>
                {job.reindex && (
                  <span className="text-[11px] px-2 py-0.5 rounded bg-violet-500/15 text-violet-300 border border-violet-500/30">
                    REINDEX
                  </span>
                )}
              </div>

              {job.commitSha && (
                <span className="inline-flex items-center gap-1.5 text-xs font-mono text-cyan-300 bg-slate-950 border border-slate-800 px-3 py-1 rounded-lg">
                  <GitCommit className="h-3.5 w-3.5" />
                  {job.commitSha.slice(0, 12)}
                </span>
              )}
            </div>

            {job.errorMessage && (
              <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 p-3 text-xs text-rose-200">
                {job.errorMessage}
              </div>
            )}

            <div className="grid grid-cols-2 md:grid-cols-4 gap-3">
              <div className="rounded-lg bg-slate-950 border border-slate-800 p-3">
                <div className="text-xs text-slate-400">Files Discovered</div>
                <div className="text-xl font-bold text-white mt-1">{job.totalFilesDiscovered}</div>
              </div>
              <div className="rounded-lg bg-slate-950 border border-slate-800 p-3">
                <div className="text-xs text-slate-400">Files Processed</div>
                <div className="text-xl font-bold text-emerald-400 mt-1">{job.filesProcessed}</div>
              </div>
              <div className="rounded-lg bg-slate-950 border border-slate-800 p-3">
                <div className="text-xs text-slate-400">Files Skipped</div>
                <div className="text-xl font-bold text-amber-400 mt-1">{job.filesSkipped}</div>
              </div>
              <div className="rounded-lg bg-slate-950 border border-slate-800 p-3">
                <div className="text-xs text-slate-400">Chunks Indexed</div>
                <div className="text-xl font-bold text-cyan-400 mt-1">{job.chunksCreated}</div>
              </div>
            </div>
          </div>

          {job.skippedFiles?.length > 0 && (
            <div className="rounded-xl border border-slate-800 bg-slate-900/70 p-5 space-y-3">
              <h2 className="text-sm font-semibold text-white">
                Skipped Files ({job.skippedFiles.length})
              </h2>
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead className="text-slate-400 border-b border-slate-800">
                    <tr>
                      <th className="py-2 pr-4">File Path</th>
                      <th className="py-2 pr-4">Reason</th>
                      <th className="py-2">Category</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/70">
                    {job.skippedFiles.map((item, idx) => (
                      <tr key={idx} className="text-slate-200">
                        <td className="py-2 pr-4 font-mono">{item.filePath}</td>
                        <td className="py-2 pr-4 text-amber-300 font-semibold">{item.reason}</td>
                        <td className="py-2 text-slate-400">{item.category || '—'}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </div>
      ) : null}
    </div>
  );
}
