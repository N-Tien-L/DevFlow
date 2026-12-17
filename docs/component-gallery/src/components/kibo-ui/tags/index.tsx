"use client";

import { XIcon } from "lucide-react";
import type { ComponentProps, ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Command,
  CommandEmpty,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList,
} from "@/components/ui/command";
import {
  Popover,
  PopoverContent,
  PopoverTrigger,
} from "@/components/ui/popover";
import { cn } from "@/lib/utils";

export type TagsProps = {
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
  children?: ReactNode;
  className?: string;
};

export function Tags({ open, onOpenChange, children, className }: TagsProps) {
  return (
    <Popover onOpenChange={onOpenChange} open={open}>
      <div className={cn("min-w-0 space-y-2", className)}>{children}</div>
    </Popover>
  );
}

export type TagsTriggerProps = ComponentProps<typeof Button>;

export const TagsTrigger = ({
  className,
  children,
  ...props
}: TagsTriggerProps) => (
  <PopoverTrigger asChild>
    <Button type="button" className={cn("w-full justify-start", className)} variant="outline" {...props}>
      {children}
    </Button>
  </PopoverTrigger>
);

export type TagsValueProps = ComponentProps<typeof Badge> & {
  removeLabel?: string;
  onRemove?: () => void;
};

export function TagsValue({ className, children, onRemove, removeLabel, ...props }: TagsValueProps) {
  return (
    <Badge className={cn("h-auto gap-1 pr-0.5", className)} {...props}>
      {children}
      {onRemove && (
        <Button type="button" aria-label={removeLabel} onClick={onRemove} size="icon-xs" variant="ghost">
          <XIcon aria-hidden="true" />
        </Button>
      )}
    </Badge>
  );
}

export type TagsContentProps = ComponentProps<typeof PopoverContent>;

export function TagsContent({ className, children, ...props }: TagsContentProps) {
  return (
    <PopoverContent
      align="start"
      className={cn("w-[var(--radix-popover-trigger-width)] max-w-[var(--radix-popover-content-available-width)] p-0", className)}
      {...props}
    >
      <Command>{children}</Command>
    </PopoverContent>
  );
}

export type TagsInputProps = ComponentProps<typeof CommandInput>;

export const TagsInput = ({ className, ...props }: TagsInputProps) => (
  <CommandInput className={cn("h-9", className)} {...props} />
);

export type TagsListProps = ComponentProps<typeof CommandList>;

export const TagsList = ({ className, ...props }: TagsListProps) => (
  <CommandList className={cn("max-h-[200px]", className)} {...props} />
);

export type TagsEmptyProps = ComponentProps<typeof CommandEmpty>;

export const TagsEmpty = ({
  children,
  className,
  ...props
}: TagsEmptyProps) => (
  <CommandEmpty className={className} {...props}>{children}</CommandEmpty>
);

export type TagsGroupProps = ComponentProps<typeof CommandGroup>;

export const TagsGroup = CommandGroup;

export type TagsItemProps = ComponentProps<typeof CommandItem>;

export const TagsItem = ({ className, ...props }: TagsItemProps) => (
  <CommandItem
    className={cn("cursor-pointer items-center justify-between", className)}
    {...props}
  />
);
