export PATH=$HOME/.local/bin:/usr/local/bin:/usr/bin:/bin
ps -eo pid,pcpu,etime,cmd --sort=-pcpu | head -10
