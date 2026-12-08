package docgithub

import (
	"context"
	"errors"
	"fmt"
)

func (c *Client) updateProjectStatus(ctx context.Context, project, item, field, option string) error {
	query := `mutation($project:ID!,$item:ID!,$field:ID!,$option:String!){updateProjectV2ItemFieldValue(input:{projectId:$project,itemId:$item,fieldId:$field,value:{singleSelectOptionId:$option}}){projectV2Item{id}}}`
	var response struct {
		UpdateProjectV2ItemFieldValue struct{ ProjectV2Item struct{ ID string } }
	}
	if err := c.projectGraphQL(ctx, query, map[string]any{"project": project, "item": item, "field": field, "option": option}, &response); err != nil {
		return err
	}
	if response.UpdateProjectV2ItemFieldValue.ProjectV2Item.ID != item {
		return fmt.Errorf("GitHub did not confirm the project item update")
	}
	return nil
}

// AdvanceProjectStatus moves an existing issue card only from the expected status.
func (c *Client) AdvanceProjectStatus(ctx context.Context, issue, project int, from, to string) (bool, error) {
	var info issueInfo
	if err := c.Request(ctx, "GET", fmt.Sprintf("/issues/%d", issue), nil, &info); err != nil {
		return false, err
	}
	if info.Number != issue || info.NodeID == "" || info.PullRequest != nil {
		return false, fmt.Errorf("expected issue #%d", issue)
	}
	m, err := c.projectMembership(ctx, info.NodeID, "", project)
	if errors.Is(err, errOutsideProject) || errors.Is(err, errArchivedItem) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if m.options[from] == "" || m.options[to] == "" {
		return false, fmt.Errorf("project %d lacks status %q or %q", project, from, to)
	}
	if m.status != m.options[from] {
		return false, nil
	}
	if err = c.updateProjectStatus(ctx, m.id, m.item, m.field, m.options[to]); err != nil {
		return false, err
	}
	return true, nil
}
