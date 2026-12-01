# PortfoLens demo

## Start the application

From `portfolens/`, start the complete local application with the existing `start.sh` setup. It starts the services and local RabbitMQ as needed; PostgreSQL must already be configured in the service environment files:

```sh
./start.sh
./start.sh status
```

With demo mode enabled, startup generates and loads five years of deterministic synthetic INFY, TCS, HDFCBANK, Sensex, and G-Sec history. The generated values are labelled synthetic and are for demonstration only. Open **http://localhost:5173**. Follow logs with `./start.sh logs`; stop the app with `./start.sh stop`.

Create the demo account and backdated portfolio through the API routes:

```sh
PORTFOLENS_API_URL=http://localhost:8000 ./scripts/populate-demo.sh
```

Open **http://localhost:5173** and sign in as **demo@portfolens.test** with password **test12345678**. The script registers the account if needed, creates/reuses a portfolio, and submits historical transactions through POST routes. It chooses dates about 9, 6, and 3 months back, and assigns random prices from 800 to 900. The API uses generated historical close prices for those demo transactions when present. Both market histories and transaction prices are synthetic and illustrative. Re-running uses idempotency keys for transactions.

Show Overview, Portfolios, holdings/transactions, Market explorer, Stock analysis, Risk analysis, MPT/optimization, and Insights. Demo prices are synthetic and illustrative. Stop the stack with `docker compose --env-file .env.compose down`.

## Kubernetes demo and resilience

The manifests in `k8s/` target Minikube, use locally built images, and expect a PostgreSQL database and RabbitMQ reachable from inside the cluster. Run every command below from the `portfolens/` repository directory (the directory containing `start.sh`, `deploy/`, and `k8s/`). The repository already includes a local `k8s/secrets.yaml`; keep its values private and edit it only if your DB, JWT, service-key, or cluster RabbitMQ settings need changes. Set up the cluster and images, then deploy:

```sh
./deploy/scripts/setup-minikube.sh
# Optional: edit your existing k8s/secrets.yaml if needed; do not replace it with the example.
kubectl apply -f k8s/secrets.yaml
./deploy/scripts/deploy-k8s.sh
kubectl get pods,svc,endpoints -n portfolens
```

If deployment commands report missing files, check `pwd` and `cd` to the repository directory first. If pods show `0/1 Running`, inspect the cause before retrying deployment:

```sh
kubectl get pods -n portfolens -o wide
kubectl get events -n portfolens --sort-by=.lastTimestamp
kubectl describe pods -n portfolens
kubectl logs -n portfolens deployment/api-gateway --all-pods=true --all-containers=true --tail=100
kubectl logs -n portfolens deployment/analytics-service --all-pods=true --all-containers=true --tail=100
kubectl logs -n portfolens deployment/workflow-coordinator --all-pods=true --all-containers=true --tail=100
```

The Spring service containers are limited to 768 MiB each. If they repeatedly exit with code 137 while starting, lower JVM heap use and allow more startup time by reapplying the checked-in `JAVA_TOOL_OPTIONS` and startup probe settings in `k8s/configmap.yaml` and `k8s/deployments.yaml`, then run `./deploy/scripts/deploy-k8s.sh` again.

The app's database is external to the cluster. The market-data deployment seeds synthetic history at startup. Forward the frontend service, keeping this terminal open:

```sh
kubectl port-forward -n portfolens service/frontend 18080:8080
```

In another terminal populate the demo through the frontend's API proxy and open **http://127.0.0.1:18080**:

```sh
PORTFOLENS_API_URL=http://127.0.0.1:18080 ./scripts/populate-demo.sh
```

To demonstrate recovery from a gateway pod failure, first show the replica and endpoint state:

```sh
kubectl get deployment api-gateway -n portfolens
kubectl get pods -n portfolens -l app=api-gateway -o wide
kubectl get endpoints api-gateway -n portfolens
```

The gateway deployment and HPA have a minimum of two replicas. In a third terminal run the included failure demonstration:

```sh
./deploy/scripts/failure-demo.sh
```

It deletes one gateway pod and waits for its replacement to become ready. Show the before/after pod list and endpoint addresses, then refresh the demo page or request the frontend health endpoint while recovery completes:

```sh
kubectl get pods -n portfolens -l app=api-gateway -o wide
kubectl get endpoints api-gateway -n portfolens
curl -fsS http://127.0.0.1:18080/healthz
```

This demonstrates Kubernetes replica self-healing and Service routing to ready gateway pods. It does not simulate database or node failure. Check application status and events with `kubectl get pods -n portfolens` and `kubectl get events -n portfolens --sort-by=.lastTimestamp`.
