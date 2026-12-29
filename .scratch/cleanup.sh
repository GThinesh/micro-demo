export PATH=$HOME/.local/bin:/usr/local/bin:/usr/bin:/bin
kubectl -n dev delete deployment mailpit --ignore-not-found
kubectl -n dev delete service mailpit --ignore-not-found
