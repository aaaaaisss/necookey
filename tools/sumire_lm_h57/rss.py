import sys, subprocess, resource
r = subprocess.run(sys.argv[1:]).returncode
print('maxrss %.2f GB' % (resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss / 1048576), flush=True); sys.exit(r)
