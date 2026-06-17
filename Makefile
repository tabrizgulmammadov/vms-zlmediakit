JAVA21_HOME := $(shell /usr/libexec/java_home -v 21 2>/dev/null)

.PHONY: k8s-secrets k8s-load k8s-apply k8s-pf k8s-pf-zlm

k8s-secrets:
	bash scripts/create-secrets.sh

k8s-load:
	kind load docker-image vms-backend:1.0.0 --name kuar-cluster

k8s-apply: k8s-secrets k8s-load
	kubectl apply -f k8s/

# Port-forward backend API to localhost:30080 (kind doesn't expose NodePorts)
k8s-pf:
	kubectl -n vms port-forward svc/vms-backend 30080:8080

# Port-forward ZLM origin HTTP API to localhost:9080
k8s-pf-zlm:
	kubectl -n vms port-forward svc/zlm-origin-headless 9080:9080
