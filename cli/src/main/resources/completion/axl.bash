# bash completion for the AXL CLI.
# Load it in the current shell:  eval "$(axl completion bash)"
# Or install it:  axl completion bash > ~/.local/share/bash-completion/completions/axl

_axl_complete() {
    local cur prev commands opts
    cur="${COMP_WORDS[COMP_CWORD]}"
    prev="${COMP_WORDS[COMP_CWORD-1]}"
    commands="chat run models test auth harness agent boss completion help version"
    opts="-h --help -v --version -m --model -k --key -s --session --base-url --max-tasks --steps"

    case "$prev" in
        -m|--model)
            local models
            models="$(axl __models 2>/dev/null | tr '\n' ' ')"
            COMPREPLY=( $(compgen -W "$models" -- "$cur") )
            return 0
            ;;
        -s|--session)
            local sessions
            sessions="$(axl __sessions 2>/dev/null | tr '\n' ' ')"
            COMPREPLY=( $(compgen -W "$sessions" -- "$cur") )
            return 0
            ;;
        completion)
            COMPREPLY=( $(compgen -W "bash zsh" -- "$cur") )
            return 0
            ;;
        -k|--key|--base-url|--max-tasks|--steps|auth)
            return 0
            ;;
    esac

    if [[ "$cur" == -* ]]; then
        COMPREPLY=( $(compgen -W "$opts" -- "$cur") )
        return 0
    fi

    # Complete the command when no command word has been typed yet.
    # Options with a value take the next word as their value.
    local -i i=1
    while (( i < COMP_CWORD )); do
        case "${COMP_WORDS[i]}" in
            -m|--model|-k|--key|-s|--session|--base-url|--max-tasks|--steps) (( i += 2 )) ;;
            -*) (( i += 1 )) ;;
            *) break ;;
        esac
    done
    if (( COMP_CWORD == i )); then
        COMPREPLY=( $(compgen -W "$commands" -- "$cur") )
        return 0
    fi
    return 0
}
complete -F _axl_complete axl
