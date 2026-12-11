# OUSL AWS DevSecOps Lab: Step-by-Step Guide

Stack: Spring Boot 3 (Java 17) → Docker → EC2 (public subnet) → RDS PostgreSQL 16 (private subnets)
CI/CD: GitHub Actions → SonarQube Cloud (quality gate) → Trivy (fails on CRITICAL) → Amazon ECR

> **About SonarQube vs SonarCloud:** SonarCloud has been renamed **SonarQube Cloud** (sonarcloud.io). This repo uses it, so it matches the rubric's "SonarCloud" item. The free plan covers private repos up to 50k lines of code, which is enough here. A self-hosted SonarQube server would need its own public EC2 with at least 2 GB RAM (t3.small or larger), so it costs more and adds work without earning extra marks.

---

## Phase 0: Prerequisites (on your laptop)

1. Install **AWS CLI v2**, **Git**, **JDK 17**, **Maven 3.9** and **Docker** (Docker is optional, for local testing).
2. Create an IAM user with admin rights for yourself (don't use root), then run `aws configure` and set region `ap-south-1`.
3. Turn on billing protection: **Billing → Budgets → Create budget → "Zero spend budget"** and enter your email. Take a screenshot for the report.
4. Edit `infra/env.sh` and set `GITHUB_REPO="<your-gh-user>/student-api"`.

```bash
chmod +x infra/*.sh
```

## Phase 1: Push the code to a private GitHub repo

```bash
git init && git add . && git commit -m "Initial Spring Boot student API"
git branch -M main
gh repo create student-api --private --source=. --push   # or create it on github.com and push
```
The first pipeline run will fail because no secrets are set yet. That's expected.

Test locally if you want (needs a local Postgres):
`mvn verify` runs the unit tests only and needs no database.

## Phase 2: Network (Task A)

```bash
./infra/01-network.sh
```
What it creates:

| Resource | Value |
|---|---|
| VPC | 10.0.0.0/16, DNS hostnames on |
| Public subnet | 10.0.1.0/24, AZ a, auto-assign public IP |
| Private DB subnets | 10.0.2.0/24 (AZ a), 10.0.3.0/24 (AZ b) |
| IGW | attached to the VPC |
| Public RT | 0.0.0.0/0 → IGW, associated with the public subnet |
| Private RT | local route only, associated with both private subnets |
| App-SG | 22 from your IP/32, 8080 from 0.0.0.0/0 |
| DB-SG | 5432 from **App-SG only** (security-group reference, not a CIDR) |

📸 Screenshots: VPC → Your VPCs, Subnets, Route tables (Routes tab **and** Subnet associations tab for each), and Security groups (Inbound rules).

## Phase 3: Database (Task B)

```bash
./infra/02-database.sh     # asks for a DB password, then waits about 10 minutes
```
- The DB subnet group spans 2 AZs, which RDS requires even for a single-AZ instance.
- Custom parameter group `ousl-pg16` sets **rds.force_ssl = 1**, so non-TLS connections are rejected. PG 15+ defaults to 1 anyway, but the custom group gives you visible evidence.
- **Publicly accessible = No**, storage is encrypted, and the instance runs Single-AZ to keep costs down.

📸 Screenshots: RDS → Databases → Connectivity & security (Publicly accessible: No, VPC, subnet group, DB-SG) and Configuration (parameter group). Also capture Parameter groups → ousl-pg16 → rds.force_ssl.

## Phase 4: ECR + GitHub OIDC role (Task D, AWS side)

```bash
./infra/03-ecr-oidc.sh
```
GitHub authenticates to AWS with **OIDC**, so no access keys are stored anywhere. The role trusts only `repo:<you>/student-api:ref:refs/heads/main`, and it can push only to this one ECR repo. ECR tags are **immutable** and every push is scanned.

GitHub may customize the OIDC `sub` claim to include the owner and repository IDs. The AWS role's trust policy must match the exact `sub` emitted by the workflow, as shown by the **Diagnose GitHub OIDC claims** step. For this repository, the observed subject is `repo:ksulakshana02@58368165/student-api@1493102517:ref:refs/heads/main`; a trust policy that still expects `repo:ksulakshana02/student-api:ref:refs/heads/main` will fail with `Not authorized to perform sts:AssumeRoleWithWebIdentity`. Update the role's `token.actions.githubusercontent.com:sub` condition to the emitted subject (and keep the audience condition set to `sts.amazonaws.com`) before rerunning the workflow. This trust-policy change is made in AWS IAM; changing the workflow cannot override the role's trust policy.

## Phase 5: SonarQube Cloud setup

1. Go to https://sonarcloud.io, sign in with GitHub, choose **Import an organization**, and allow access to the `student-api` repo.
2. Choose **Analyze new project**, select `student-api`, and for "new code" pick **Previous version**.
3. **Administration → Analysis Method → turn OFF Automatic Analysis.** This matters: CI-based analysis fails while automatic analysis is on.
4. Note your **Organization key** and **Project key** (Project → Information).
5. Go to **My Account → Security → Generate token** and copy it.
6. The quality gate is the default "Sonar way", which is fine.

## Phase 6: GitHub secrets and variables

Repo → Settings → Secrets and variables → Actions:

| Type | Name | Value |
|---|---|---|
| Secret | `SONAR_TOKEN` | token from step 5.5 |
| Secret | `AWS_ROLE_ARN` | printed by `03-ecr-oidc.sh` |
| Variable | `SONAR_ORGANIZATION` | org key |
| Variable | `SONAR_PROJECT_KEY` | project key |
| Variable | `AWS_REGION` | `ap-south-1` |
| Variable | `ECR_REPOSITORY` | `student-api` |

Then re-run the pipeline from **Actions → DevSecOps Pipeline → Run workflow**, or push any commit.

Pipeline flow (`.github/workflows/devsecops.yml`):
1. **build-test-sast**: `mvn verify` (compile + JUnit + JaCoCo coverage), then the Sonar scan with `sonar.qualitygate.wait=true`. **The job fails if the quality gate fails.**
2. **container** (runs only if job 1 passed): `docker build` tagged with `${{ github.sha }}`, a Trivy full report (saved as an artifact), then a Trivy **CRITICAL gate with exit-code 1**, then OIDC login and an ECR push.

> **Trivy security note:** On 19 March 2026, attackers hijacked almost every `aquasecurity/trivy-action` tag (CVE-2026-33634). `0.35.0` was not affected because it's an immutable release, so the workflow pins that version plus Trivy binary `v0.69.3`. For full marks on supply-chain hygiene, replace `@0.35.0` with its full commit SHA from the release page. This makes a good viva talking point.

📸 Screenshots: a green Actions run with both jobs, the Sonar project page showing **Quality Gate: Passed**, the Trivy step log or the `trivy-report` artifact, and ECR → student-api → the image tagged with the SHA.

If Trivy fails on a CRITICAL:
- If it's in the OS layer, the Dockerfile already runs `apk upgrade`. Rebuild, since a newer base image digest usually fixes it.
- If it's in a jar (Tomcat or Spring), bump `spring-boot-starter-parent` in `pom.xml` to the latest 3.5.x.
- Only as a last resort, add a `.trivyignore` entry with a justification comment. Be ready to defend it in the viva.

## Phase 7: EC2 + run the container (Task C)

```bash
./infra/04-ec2.sh
ssh -i ousl-key.pem ec2-user@<PUBLIC_IP>
```
On the instance:
```bash
docker --version                                  # Docker installed by user-data
cat > /opt/student-api/app.env <<'EOF'
DB_HOST=<value of DB_HOST from infra/.state>
DB_NAME=studentdb
DB_USER=appadmin
DB_PASSWORD=<your password>
EOF
chmod 600 /opt/student-api/app.env
```
Copy the deploy script over from your laptop (`scp -i ousl-key.pem infra/deploy-on-ec2.sh ec2-user@<IP>:~`), then run:
```bash
chmod +x deploy-on-ec2.sh
./deploy-on-ec2.sh <full git commit SHA of the green run>
docker ps                     # STATUS should show (healthy)
docker exec student-api id    # uid=100(app), not root  ← screenshot
```

Optional TLS proof from the EC2 host:
```bash
psql "host=$DB_HOST dbname=studentdb user=appadmin sslmode=verify-full sslrootcert=/opt/student-api/certs/global-bundle.pem" \
  -c "select ssl, version from pg_stat_ssl where pid = pg_backend_pid();"
```

Container hardening, as defence-in-depth talking points: a multi-stage build with no JDK or Maven in the runtime image, an Alpine JRE base, a non-root `app` user, `--read-only` root FS, `--cap-drop ALL`, `no-new-privileges`, a memory limit, IMDSv2 required on the instance, and an encrypted EBS volume.

## Phase 8: Verify (these are also your demo commands)

```bash
IP=<PUBLIC_IP>
curl -s http://$IP:8080/actuator/health
# {"status":"UP","components":{"db":{"status":"UP"},"diskSpace":{"status":"UP"},"ping":{"status":"UP"}}}

curl -s -X POST http://$IP:8080/api/students -H 'Content-Type: application/json' \
  -d '{"name":"Nimal Silva","email":"nimal@ousl.lk","course":"Cloud Computing"}'
curl -s http://$IP:8080/api/students
curl -s http://$IP:8080/api/students/1
curl -s -X PUT http://$IP:8080/api/students/1 -H 'Content-Type: application/json' \
  -d '{"name":"Nimal Silva","email":"nimal@ousl.lk","course":"DevSecOps"}'
curl -s -X DELETE http://$IP:8080/api/students/1 -w '%{http_code}\n'
```
📸 Screenshots: the health JSON and the create + list responses.

Endpoints: `GET/POST /api/students`, `GET/PUT/DELETE /api/students/{id}`.

## Phase 9: Report (8–12 pages)

1. Introduction and architecture diagram (draw.io using the AWS icon set). Label the VPC CIDR, both AZs, the 3 subnets with CIDRs, the IGW, both route tables, App-SG and DB-SG with their rules, EC2, RDS, ECR, and GitHub Actions with arrows.
2. Configuration tables (copy the Phase 2 table).
3. Implementation steps with screenshots (Phases 2–8).
4. DevSecOps evidence: Sonar gate, Trivy output, ECR image.
5. Security design: least-privilege SGs, OIDC instead of keys, TLS verify-full, non-root container, no public DB.
6. FinOps: cost table and teardown evidence.
7. Conclusion.

### FinOps estimate (ap-south-1, on-demand, 730 hrs/month, approximate)

Check these figures in the **AWS Pricing Calculator** and paste its link or a screenshot.

| Item | Approx. USD / month |
|---|---|
| EC2 t3.micro | ~8.2 |
| EBS gp3 8 GB | ~0.7 |
| Public IPv4 address ($0.005/hr) | ~3.7 |
| RDS db.t3.micro PostgreSQL, Single-AZ | ~15 |
| RDS storage gp2 20 GB | ~2.6 |
| ECR (< 1 GB) | ~0.1 |
| **Total** | **≈ $30 / month** (≈ $1 per day) |

Multi-AZ RDS would roughly double the DB line. Mention this as the cost-versus-resilience trade-off. AWS free tier rules changed in July 2025, with newer accounts getting credits instead of 12-month free usage, so state which applies to your account.

## Phase 10: Viva prep (the 9-minute Q&A)

- **Why is RDS in two private subnets but Single-AZ?** A DB subnet group must span 2 or more AZs. This means you can switch to Multi-AZ (a synchronous standby in AZ-b with automatic failover in about 60–120 s) with no network change. Single-AZ keeps the lab cheap.
- **How is the DB isolated?** There are three layers. The private route table has no IGW route, the DB is not publicly accessible, and DB-SG only allows 5432 from the App-SG group ID, so even another host in the VPC can't connect.
- **Why reference a security group rather than 10.0.1.0/24?** It's identity-based, so only ENIs carrying App-SG can connect, and it still works if the app's IP changes.
- **Failure domains:** Region, then AZ, then host. Your EC2 is a single point of failure in AZ-a. The fix is an ALB plus an Auto Scaling Group across 2 public subnets, and a NAT or VPC endpoints for private app subnets.
- **Why OIDC?** It issues short-lived STS credentials scoped to repo and branch, so there are no static keys to leak or rotate.
- **How do you resolve a CVE?** Identify the package and fixed version in the Trivy output, bump the base image or dependency, rebuild, and rescan. Use `.trivyignore` only with a justification and an expiry date.
- **What does the Sonar quality gate check?** Conditions on *new code*: no new bugs or vulnerabilities, security hotspots reviewed, coverage ≥ 80%, and duplication ≤ 3%.
- **Why a multi-stage build?** The runtime image has only a JRE and the jar, with no compiler, Maven or source code, which means a smaller image and fewer CVEs.

## Phase 11: Teardown (after the viva)

```bash
./infra/99-teardown.sh     # type DELETE
```
It deletes EC2, the key pair, RDS (no snapshot), subnet and parameter groups, ECR, IAM roles, SGs, route tables, the IGW, subnets and the VPC, then prints empty verification queries. 📸 Screenshot that output and the Billing dashboard for the report. You can keep the GitHub OIDC provider, since it's free.
