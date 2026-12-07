#!/usr/bin/env bash
set -euo pipefail

issue=$(gh api "repos/$GITHUB_REPOSITORY/issues/$ISSUE_NUMBER")
if [[ $GITHUB_EVENT_NAME != issues ]] ||
    ! jq -e '.state == "open" and all(.labels[]; .name != "ready-for-agent")' <<< "$issue" > /dev/null; then
    printf '%s\n' "$issue"
    exit 0
fi

# GraphQL resolves these variables from the gh arguments below.
# shellcheck disable=SC2016
query='query($owner: String!, $repo: String!, $number: Int!, $endCursor: String) {
  repository(owner: $owner, name: $repo) {
    issue(number: $number) {
      closedByPullRequestsReferences(first: 100, after: $endCursor, includeClosedPrs: false) {
        nodes { number state }
        pageInfo { hasNextPage endCursor }
      }
    }
  }
}'
closing_pr=$(gh api graphql --paginate -f query="$query" -f owner="${GITHUB_REPOSITORY%/*}" \
    -f repo="${GITHUB_REPOSITORY#*/}" -F number="$ISSUE_NUMBER" |
    jq -sc '[.[].data.repository.issue.closedByPullRequestsReferences.nodes[] | select(.state == "OPEN") | .number][0]')
jq --argjson pr "$closing_pr" '. + {open_closing_pr: $pr}' <<< "$issue"
