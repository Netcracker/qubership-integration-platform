/**
 * @jest-environment jsdom
 */
import { render, screen } from "@testing-library/react";
import { ApplyFormButton } from "../../src/components/ApplyFormButton";

describe("ApplyFormButton", () => {
  it("should label itself Apply when no children are given", () => {
    render(<ApplyFormButton formId="settings-form" />);
    expect(screen.getByRole("button", { name: "Apply" })).toBeInTheDocument();
  });

  it("should label itself with the children it is given", () => {
    render(<ApplyFormButton formId="settings-form">Save</ApplyFormButton>);
    expect(screen.getByRole("button", { name: "Save" })).toBeInTheDocument();
  });
});
