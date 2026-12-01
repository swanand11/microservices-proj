#!/bin/sh
set -eu

namespace=portfolens
deployment=api-gateway
selector=app=api-gateway
timeout_seconds=${FAILURE_DEMO_TIMEOUT:-180}

replicas="$(kubectl get deployment "$deployment" -n "$namespace" -o jsonpath='{.spec.replicas}')"
ready="$(kubectl get deployment "$deployment" -n "$namespace" -o jsonpath='{.status.readyReplicas}')"
if [ -z "$replicas" ] || [ "$replicas" -lt 2 ] || [ "${ready:-0}" -lt 2 ]; then
  echo "Need at least two ready api-gateway replicas; currently ready=${ready:-0}, desired=${replicas:-unknown}." >&2
  exit 1
fi

pods="$(kubectl get pods -n "$namespace" -l "$selector" -o jsonpath='{.items[*].metadata.name}')"
old_pod="$(printf '%s\n' "$pods" | awk '{print $1}')"
if [ -z "$old_pod" ]; then
  echo "No api-gateway pod was found." >&2
  exit 1
fi

echo "Before: $ready/$replicas api-gateway pods are ready."
kubectl get pods -n "$namespace" -l "$selector" -o wide
old_ready_pods="$(kubectl get pods -n "$namespace" -l "$selector" -o jsonpath='{range .items[?(@.status.containerStatuses[0].ready==true)]}{.metadata.name}{" "}{end}')"
echo "Deleting $old_pod to simulate a pod failure. Kubernetes should replace it."
kubectl delete pod "$old_pod" -n "$namespace" --wait=false

deadline=$(( $(date +%s) + timeout_seconds ))
replacement_ready=0
while [ "$(date +%s)" -lt "$deadline" ]; do
  ready="$(kubectl get deployment "$deployment" -n "$namespace" -o jsonpath='{.status.readyReplicas}' 2>/dev/null || true)"
  pods="$(kubectl get pods -n "$namespace" -l "$selector" -o jsonpath='{.items[*].metadata.name}' 2>/dev/null || true)"
  new_ready_pods="$(kubectl get pods -n "$namespace" -l "$selector" -o jsonpath='{range .items[?(@.status.containerStatuses[0].ready==true)]}{.metadata.name}{" "}{end}' 2>/dev/null || true)"
  if [ "${ready:-0}" -ge "$replicas" ]; then
    new_pod_ready=0
    for candidate in $new_ready_pods; do
      case " $old_ready_pods " in
        *" $candidate "*) ;;
        *) new_pod_ready=1 ;;
      esac
    done
    if [ "$new_pod_ready" -eq 1 ]; then replacement_ready=1; break; fi
  fi
  sleep 2
done

if [ "$replacement_ready" -ne 1 ]; then
  echo "Gateway did not return to $replicas ready replicas within ${timeout_seconds}s." >&2
  kubectl get pods -n "$namespace" -l "$selector" -o wide >&2
  kubectl describe deployment "$deployment" -n "$namespace" >&2
  exit 1
fi

echo "After: replacement pod is ready; $replicas/$replicas replicas are available."
kubectl get deployment "$deployment" -n "$namespace"
kubectl get pods -n "$namespace" -l "$selector" -o wide
echo "The Service continues routing to ready pods: kubectl get endpoints api-gateway -n $namespace"
echo "For a live request check, start this in another terminal if needed: kubectl port-forward -n $namespace service/frontend 18080:8080"
echo "Then run: curl -fsS http://127.0.0.1:18080/healthz"
