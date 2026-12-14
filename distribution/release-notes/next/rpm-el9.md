---
type: feature
area: Configuration and Distribution
---
- RPM packages for RHEL 9 and compatible systems (`el9`), besides the existing RHEL 8 packages. Add the repository with `sudo yum-config-manager --add-repo https://membrane.github.io/rpm/stable/el9/membrane.repo`.
- RPM package: Membrane 7 now starts with the packaged default `/etc/membrane/proxies.xml`. Before, it stopped with `Attribute 'hotDeploy' is not allowed to appear in element 'router'`.
