package com.shiftwise.ai.kubeoptix.settings;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@ApplicationScoped
public class LlmModelDiscoveryService {
    private static final Logger LOG = Logger.getLogger(LlmModelDiscoveryService.class);
    private static final Duration DEFAULT_BUDGET = Duration.ofSeconds(150);

    Map<LlmProvider, LlmDiscoveryAdapter> adapters = Map.of();
    Duration budget = DEFAULT_BUDGET;

    @Inject
    void registerAdapters(Instance<LlmDiscoveryAdapter> discovered) {
        Map<LlmProvider, LlmDiscoveryAdapter> registered = new HashMap<>();
        for (LlmDiscoveryAdapter adapter : discovered) {
            if (registered.putIfAbsent(adapter.provider(), adapter) != null) {
                throw new IllegalStateException("Duplicate LLM discovery provider: " + adapter.provider());
            }
        }
        adapters = Map.copyOf(registered);
    }

    public record DiscoveryResult(List<String> models, int inconclusive, int checked, int notStarted,
            boolean deadlineReached) {
        public DiscoveryResult(List<String> models, int inconclusive, int checked, int notStarted) {
            this(models, inconclusive, checked, notStarted, notStarted > 0);
        }
    }

    private record ModelResult(int index, boolean started, LlmDiscoveryAdapter.ValidationOutcome outcome) {}

    private static final class Pending {
        boolean started;
        boolean cancelled;
    }

    public DiscoveryResult discover(LlmProvider provider, String credential) {
        long start = System.nanoTime();
        String correlation = UUID.randomUUID().toString();
        if (provider == null) {
            throw new LlmModelDiscoveryException(400, "provider must be provided");
        }
        LlmDiscoveryAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new LlmModelDiscoveryException(400, "Unknown LLM provider");
        }
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "credential must be provided or configured");
        }
        if (adapter.concurrency() < 1 || adapter.concurrency() > 4) {
            throw new IllegalStateException("Invalid LLM discovery concurrency");
        }

        ExecutorService executor = Executors.newFixedThreadPool(adapter.concurrency());
        Map<Future<ModelResult>, Pending> pending = new LinkedHashMap<>();
        Future<List<String>> catalog = null;
        try {
            catalog = executor.submit(() -> adapter.catalog(credential));
            List<String> models = catalog.get(remaining(start), TimeUnit.NANOSECONDS);
            LOG.infof("llm_discovery correlation=%s provider=%s stage=catalog duration_ms=%d count=%d",
                    correlation, provider.value(), elapsedMillis(start), models.size());
            CompletionService<ModelResult> completions = new ExecutorCompletionService<>(executor);
            boolean[] confirmed = new boolean[models.size()];
            int next = 0;
            int checked = 0;
            int inconclusive = 0;
            int notStarted = 0;
            boolean deadlineReached = false;
            while (next < models.size() || !pending.isEmpty()) {
                while (next < models.size() && pending.size() < adapter.concurrency() && remaining(start) > 0) {
                    int index = next++;
                    Pending task = new Pending();
                    Future<ModelResult> future = completions.submit(() -> {
                        synchronized (task) {
                            if (task.cancelled || remaining(start) == 0) {
                                return new ModelResult(index, false, LlmDiscoveryAdapter.ValidationOutcome.INCONCLUSIVE);
                            }
                            task.started = true;
                        }
                        return new ModelResult(index, true, adapter.validate(models.get(index), credential));
                    });
                    pending.put(future, task);
                }
                long remaining = remaining(start);
                Future<ModelResult> completed = remaining > 0
                        ? completions.poll(remaining, TimeUnit.NANOSECONDS) : completions.poll();
                if (completed == null) {
                    deadlineReached = true;
                    break;
                }
                pending.remove(completed);
                try {
                    ModelResult result = completed.get();
                    if (!result.started()) {
                        notStarted++;
                        deadlineReached = true;
                    } else if (result.outcome() == LlmDiscoveryAdapter.ValidationOutcome.CONFIRMED) {
                        checked++;
                        confirmed[result.index()] = true;
                    } else {
                        checked++;
                        if (result.outcome() == LlmDiscoveryAdapter.ValidationOutcome.INCONCLUSIVE) {
                            inconclusive++;
                        }
                    }
                } catch (ExecutionException exception) {
                    checked++;
                    if (exception.getCause() instanceof LlmModelDiscoveryException discovery
                            && adapter.isInconclusive(discovery)) {
                        LOG.warnf("Model validation inconclusive for provider %s: provider status %s",
                                provider.value(), discovery.providerStatusCode() == 0
                                        ? "transport" : Integer.toString(discovery.providerStatusCode()));
                        inconclusive++;
                    } else {
                        throw propagate(exception);
                    }
                }
            }
            notStarted += models.size() - next;
            for (Map.Entry<Future<ModelResult>, Pending> entry : pending.entrySet()) {
                Pending task = entry.getValue();
                synchronized (task) {
                    task.cancelled = true;
                    entry.getKey().cancel(true);
                    if (task.started) {
                        checked++;
                        inconclusive++;
                    } else {
                        notStarted++;
                    }
                }
            }
            List<String> verified = new ArrayList<>();
            for (int index = 0; index < models.size(); index++) {
                if (confirmed[index]) {
                    verified.add(models.get(index));
                }
            }
            LOG.infof("llm_discovery correlation=%s provider=%s stage=complete duration_ms=%d checked=%d confirmed=%d inconclusive=%d not_started=%d deadline=%s",
                    correlation, provider.value(), elapsedMillis(start), checked, verified.size(), inconclusive,
                    notStarted, deadlineReached);
            return new DiscoveryResult(List.copyOf(verified), inconclusive + notStarted, checked, notStarted,
                    deadlineReached);
        } catch (LlmModelDiscoveryException exception) {
            LOG.warnf("llm_discovery correlation=%s provider=%s stage=verification category=%s duration_ms=%d provider_status=%s",
                    correlation, provider.value(), exception.category(), elapsedMillis(start),
                    exception.providerStatusCode() == 0 ? "none" : Integer.toString(exception.providerStatusCode()));
            throw exception;
        } catch (TimeoutException exception) {
            LOG.warnf("llm_discovery correlation=%s provider=%s stage=catalog category=timeout duration_ms=%d",
                    correlation, provider.value(), elapsedMillis(start));
            throw new LlmModelDiscoveryException(504, "LLM provider catalog discovery timed out.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "LLM provider model discovery was interrupted.", exception);
        } catch (ExecutionException exception) {
            LlmModelDiscoveryException failure = propagate(exception);
            LOG.warnf("llm_discovery correlation=%s provider=%s stage=catalog category=failure duration_ms=%d provider_status=%s",
                    correlation, provider.value(), elapsedMillis(start), failure.providerStatusCode() == 0
                            ? "none" : Integer.toString(failure.providerStatusCode()));
            throw failure;
        } finally {
            if (catalog != null) {
                catalog.cancel(true);
            }
            pending.forEach((future, task) -> {
                synchronized (task) {
                    task.cancelled = true;
                    future.cancel(true);
                }
            });
            executor.shutdownNow();
        }
    }

    private long remaining(long start) {
        return Math.max(0, budget.toNanos() - (System.nanoTime() - start));
    }

    private long elapsedMillis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private LlmModelDiscoveryException propagate(ExecutionException exception) {
        if (exception.getCause() instanceof LlmModelDiscoveryException discovery) {
            return discovery;
        }
        if (exception.getCause() instanceof IllegalArgumentException) {
            return new LlmModelDiscoveryException(400, "Invalid provider credential or service configuration.");
        }
        return new LlmModelDiscoveryException(502, "LLM provider discovery failed.", exception.getCause());
    }
}
